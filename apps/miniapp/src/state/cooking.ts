import { FlowError, newId, request, Uploaded } from '../services/flow-api'
import { cloudbaseBusinessEnabled } from '../services/environment'
import { ModelTask, runModelTask } from '../services/cloudbase-business'

type Action = 'recognize' | 'generate' | 'replace' | 'refreshMenu'
type PageState = 'confirm' | 'recipe'
type Ingredient = {key: string; name: string; role: string; amount: string; bring: boolean}
export type Recipe = {dishId?: string; name: string; ingredients: Ingredient[]; steps: {text: string; ingredientKeys: string[]}[]}
type Menu = {recipe: Recipe; dishes?: Recipe[]; diners?: number}
type Recognition = {operationId: string; version: number; items: string[]; budgetRemainingMs?: number}
type Candidate = {operationId: string; resultId: string; baseVersion: number; finalItems: string[];
  expiresAt: string; budgetRemainingMs: number} & Menu
type TaskReply = {operationId: string; state: 'TASK'; budgetRemainingMs: number; task: ModelTask}
type Delivered = {operationId: string; resultId: string; version: number; finalItems: string[];
  expiresAt: string; deliveryState?: 'DELIVERED'} & Menu
type Lookup = Partial<Recognition & Delivered> & {lookupState: string; code?: string}
type Receipt = {state: string; version: number; resultId: string}
type Pending = {key: string; action: Action; input: Record<string, unknown>; operationId?: string;
  decision?: {resultId: string; baseVersion: number}}
type Retry = {operationId: string; items: string[]; recognitionId: string; diners: number}

const messages: Record<string, string> = {
  INVALID_INPUT: '请检查食材名称和数量。',
  SESSION_EXPIRED: '登录已失效，请重试。',
  RESOURCE_UNAVAILABLE: '当前流程不可用，请重新选图。',
  FLOW_CONFLICT: '当前流程已变化，请核对或重新识别。',
  KEY_CONFLICT: '当前操作已变化，请重试。',
  RECOGNITION_FAILED: '识别失败，可用原图重试。',
  GENERATION_FAILED: '生成失败，请重试。',
  TIMEOUT: '网络响应超时，请稍后重试。',
  PERSONAL_LIMIT: '今日个人额度已用完，到下一自然日可重试。',
  GLOBAL_LIMIT: '今日全局额度已用完，到下一自然日可重试。',
  IMAGE_EXPIRED: '原图已过期，请重新选图。',
  SAVE_FAILED: '保存失败，请重试。',
  OP_RUNNING: '操作仍在处理，请稍后核对。'
}
const timeoutCodes = new Set(['TIMEOUT', 'RECOGNITION_TIMEOUT', 'GENERATION_TIMEOUT', 'OP_RUNNING'])
const RECOGNITION_WAIT_MS = 30_000
const RECIPE_WAIT_MS = 55_000
const RECIPE_STATUS_WAIT_MS = 5_000
const recipeProgress = {
  submitting: '正在提交菜谱请求…',
  running: '已受理，正在后台生成…',
  confirming: '菜谱已生成，正在确认…'
}
const paths = {recognize: 'recognitions', generate: 'recipes', replace: 'replacements', refreshMenu: 'replacements'}

function monotonic() {
  const engine = typeof wx.getPerformance === 'function'
    ? wx.getPerformance() as unknown as {now?: () => number} : undefined
  return typeof engine?.now === 'function' ? engine.now() : Date.now()
}

export class Cooking {
  page: PageState = 'confirm'
  items: string[] = []
  result?: Delivered
  diners = 2
  selectedIndex = 0
  busy = ''
  message = ''
  private readonly savedDishes = new Set<number>()
  private version: number
  private recognition?: {id: string; until: number}
  private awaitingMenu = false
  private pending?: Pending
  private retry?: Retry
  private eventQueue: {kind: 'LIST_SHOWN' | 'RECIPE_SHOWN'; operationId: string; resultId?: string}[] = []
  private reporting = false
  private readonly reported = new Set<string>()
  private listener?: () => void
  private blockedUntil = 0

  constructor(readonly image: Uploaded, private readonly authorize: (refresh?: boolean) => Promise<string>,
              private readonly leave: (message: string) => void, private readonly now = Date.now,
              private readonly timer = monotonic, private readonly imagePath = '') {
    this.version = image.version
  }

  get editable() { return !!this.recognition && this.now() < this.recognition.until }
  get recognitionId() { return this.editable ? this.recognition?.id : undefined }
  get canGenerate() { return this.editable && this.items.length > 0 }
  get minDishes() { return Math.min(this.diners + 1, 6) }
  get generating() { return Object.values(recipeProgress).includes(this.busy) }
  get waitingForMenu() { return this.awaitingMenu && this.generating }
  get recipeStatus() {
    return this.awaitingMenu && this.busy === recipeProgress.running
      ? `正在为 ${this.diners} 人搭配今日菜单` : this.busy || this.message
  }
  get checking() { return !!this.pending }
  get limited() { return this.now() < this.blockedUntil }
  get dishes() { return this.awaitingMenu ? [] : this.result?.dishes ?? (this.result ? [this.result.recipe] : []) }
  get selectedDish() { return this.dishes[this.selectedIndex] }
  get saved() { return this.savedDishes.has(this.selectedIndex) }

  subscribe(listener: () => void) {
    this.listener = listener
    return () => { if (this.listener === listener) this.listener = undefined }
  }

  private publish() { this.listener?.() }

  private async run(label: string, action: () => Promise<void>) {
    if (this.busy) return
    this.busy = label
    this.message = ''
    this.publish()
    try {
      await action()
    } catch (failure) {
      const error = failure instanceof FlowError ? failure : new FlowError('SERVICE_UNAVAILABLE')
      if (error.code === 'IMAGE_EXPIRED' || error.code === 'RESOURCE_UNAVAILABLE' ||
          error.code === 'INTERNAL_ACCESS_DENIED') {
        this.leave(error.code === 'INTERNAL_ACCESS_DENIED' ? '仅向受邀账户开放。' : messages[error.code])
      } else if (error.code === 'RESULT_EXPIRED') {
        this.recover()
      } else {
        if (error.code === 'PERSONAL_LIMIT' || error.code === 'GLOBAL_LIMIT') {
          const chinaOffset = 8 * 60 * 60 * 1000
          const day = 24 * 60 * 60 * 1000
          this.blockedUntil = (Math.floor((this.now() + chinaOffset) / day) + 1) * day - chinaOffset
        }
        this.message = messages[error.code] || '暂时无法完成，请重试。'
      }
    } finally {
      this.busy = ''
      this.publish()
    }
  }

  private async send<T>(method: 'GET' | 'POST' | 'PUT', path: string, body?: Record<string, unknown>,
                        key?: string, timeout?: number): Promise<T> {
    if (timeout !== undefined && timeout <= 0) throw new FlowError('TIMEOUT')
    const deadline = timeout === undefined ? undefined : this.timer() + timeout
    let expired = false
    const send = async (refresh?: boolean) => {
      const token = await this.authorize(refresh)
      const remaining = deadline === undefined ? undefined : Math.floor(deadline - this.timer())
      if (expired || (remaining !== undefined && remaining <= 0)) throw new FlowError('TIMEOUT')
      return request<T>(token, method, path, body, key, remaining)
    }
    const perform = async () => {
      try {
        return await send()
      } catch (error) {
        if (!(error instanceof FlowError) || error.code !== 'SESSION_EXPIRED' || expired) throw error
        // Reauthenticate within the live process and let the same authorized resource decide ownership.
        return send(true)
      }
    }
    if (timeout === undefined) return perform()
    let timer: ReturnType<typeof setTimeout> | undefined
    const cutoff = new Promise<never>((_, reject) => {
      timer = setTimeout(() => { expired = true; reject(new FlowError('TIMEOUT')) }, timeout)
    })
    return Promise.race([perform(), cutoff]).finally(() => { if (timer !== undefined) clearTimeout(timer) })
  }

  private flow(path: string) { return '/flows/' + this.image.flowId + '/' + path }

  recognize() { return this.invoke('recognize') }
  generate() { return this.invoke('generate') }
  replace() { return this.invoke('replace') }
  refreshMenu() { return this.invoke('refreshMenu') }

  selectDiners(diners: number) {
    if (!this.editable || this.page !== 'confirm' || this.busy || this.pending ||
        !Number.isInteger(diners) || diners < 1 || diners > 6) return
    this.diners = diners
    this.publish()
  }

  selectDish(index: number) {
    if (this.busy || this.pending || this.page !== 'recipe' || !Number.isInteger(index) || !this.dishes[index]) return
    this.selectedIndex = index
    this.publish()
  }

  private invoke(action: Action) {
    if (this.busy) return Promise.resolve()
    if (this.pending) return this.check()
    if (this.limited) return Promise.resolve()
    if (action === 'generate' && !this.canGenerate) {
      if (!this.editable) this.recover()
      this.publish()
      return Promise.resolve()
    }
    if ((action === 'replace' || action === 'refreshMenu') &&
        (!this.result || this.now() >= Date.parse(this.result.expiresAt))) {
      this.recover()
      this.publish()
      return Promise.resolve()
    }
    if (action === 'generate') {
      this.awaitingMenu = true
      this.page = 'recipe'
    }
    const creatingRecipe = action !== 'recognize'
    return this.run(creatingRecipe ? recipeProgress.submitting : '正在识别（计次）', async () => {
      const deadline = this.timer() + (action === 'recognize' ? RECOGNITION_WAIT_MS : RECIPE_WAIT_MS)
      const input: Record<string, unknown> = action === 'recognize' ? {} : action === 'generate'
        ? {recognitionId: this.recognition!.id, items: [...this.items], version: this.version, diners: this.diners}
        : {resultId: this.result!.resultId, version: this.version}
      if (action === 'replace') input.dishId = this.selectedDish?.dishId || 'd' + (this.selectedIndex + 1)
      if (action === 'refreshMenu') {
        input.scope = 'MENU'
        if (this.result?.diners === undefined) input.diners = this.diners
      }
      if (action === 'generate' && this.retry && this.retry.recognitionId === this.recognition?.id &&
          this.retry.diners === this.diners &&
          JSON.stringify(this.retry.items) === JSON.stringify(this.items)) {
        input.retryOf = this.retry.operationId
      }
      const pending: Pending = {key: await newId(), action, input}
      try {
        const admission = creatingRecipe && cloudbaseBusinessEnabled
          ? Math.min(deadline, this.timer() + RECIPE_STATUS_WAIT_MS) : deadline
        const dispatch = () => this.post<Recognition | Candidate | TaskReply>(pending, admission)
        let response = await this.resendWithinBudget(dispatch, admission)
        pending.operationId = response.operationId
        const cutoff = Math.min(deadline, this.timer() + (response.budgetRemainingMs ?? 0))
        if (this.timer() >= cutoff) throw new FlowError('TIMEOUT')
        if ('state' in response && response.state === 'TASK') {
          if (!cloudbaseBusinessEnabled) throw new FlowError('SERVICE_UNAVAILABLE')
          if (creatingRecipe) {
            this.busy = recipeProgress.running
            this.publish()
          }
          const signed = await runModelTask(response.task, this.imagePath, Math.floor(cutoff - this.timer()))
          response = await this.send<Recognition | Candidate>('POST',
            this.flow('operations/' + response.operationId + '/model-result'),
            {taskId: response.task.taskId, result: signed}, undefined, Math.floor(cutoff - this.timer()))
          if (this.timer() >= cutoff) throw new FlowError('TIMEOUT')
        }
        if (action === 'recognize' && 'items' in response) {
          this.applyRecognition(response)
        } else if ('baseVersion' in response) {
          this.busy = recipeProgress.confirming
          this.publish()
          const decision = {resultId: response.resultId, baseVersion: response.baseVersion}
          pending.decision = decision
          const confirm = () => this.decide(pending, 'ACCEPT', cutoff)
          const receipt = await this.resendWithinBudget(confirm, cutoff)
          if (this.timer() >= cutoff || receipt.state !== 'DELIVERED') throw new FlowError('TIMEOUT')
          this.applyRecipe({...response, version: receipt.version}, action)
        } else {
          throw new FlowError('TIMEOUT')
        }
      } catch (failure) {
        const error = failure instanceof FlowError ? failure : new FlowError('NETWORK')
        pending.operationId ??= error.operationId
        if (timeoutCodes.has(error.code) || error.code === 'NETWORK' || pending.decision) {
          this.pending = pending
          this.message = action === 'recognize' ? '识别未能及时完成，请先核对。' : '生成未能及时完成，请先核对。'
          if (pending.operationId && !pending.decision && error.code !== 'OP_RUNNING') {
            void this.decide(pending, 'CANCEL', this.timer() + RECIPE_STATUS_WAIT_MS).catch(() => {})
          }
          return
        }
        // 服务端已受理但本地未能继续时主动释放占用，避免下次新键请求等原操作超时前返回 FLOW_CONFLICT。
        if (pending.operationId && !pending.decision && error.code !== 'OP_RUNNING') {
          await this.decide(pending, 'CANCEL', this.timer() + RECIPE_STATUS_WAIT_MS).catch(() => {})
        }
        if (action === 'generate' && error.code === 'GENERATION_FAILED') this.rememberRetry(pending)
        throw error
      }
    })
  }

  private async resendWithinBudget<T>(send: () => Promise<T>, deadline: number): Promise<T> {
    try {
      return await send()
    } catch (error) {
      if (!(error instanceof FlowError) || error.code !== 'NETWORK' || this.timer() >= deadline) throw error
      return send()
    }
  }

  private post<T>(pending: Pending, deadline: number) {
    const remaining = Math.floor(deadline - this.timer())
    if (remaining <= 0) throw new FlowError('TIMEOUT')
    return this.send<T>('POST', this.flow(paths[pending.action]), pending.input, pending.key, remaining)
  }

  private decide(pending: Pending, action: 'ACCEPT' | 'CANCEL', deadline?: number) {
    const remaining = deadline === undefined ? undefined : Math.floor(deadline - this.timer())
    if (remaining !== undefined && remaining <= 0) throw new FlowError('TIMEOUT')
    return this.send<Receipt>('PUT', this.flow('operations/' + pending.operationId + '/decision'),
      action === 'ACCEPT' ? {action, ...pending.decision} : {action}, undefined, remaining)
  }

  check() {
    const pending = this.pending
    if (!pending) return Promise.resolve()
    return this.run('正在核对（不计次）', async () => {
      const found = await this.send<Lookup>('GET', this.flow('lookups/' + pending.key), undefined, undefined,
        RECIPE_STATUS_WAIT_MS)
      if (found.lookupState === 'RUNNING' || found.lookupState === 'CANDIDATE') {
        this.message = '操作仍在处理，请稍后核对。'
        return
      }
      if (found.lookupState === 'DELIVERED') {
        if (pending.action === 'recognize') {
          if (found.items && found.operationId && found.version !== undefined) {
            this.applyRecognition(found as Recognition)
          } else {
            this.recognition = undefined
            this.recover()
          }
        } else if (pending.decision && pending.operationId) {
          try {
            const receipt = await this.decide(pending, 'ACCEPT')
            if (receipt.state !== 'DELIVERED') throw new FlowError('FLOW_CONFLICT')
            this.applyRecipe(await this.post<Delivered>(pending, this.timer() + 15000), pending.action)
          } catch (error) {
            if (error instanceof FlowError && error.code === 'FLOW_CONFLICT' && error.data) {
              this.applyRecipe(error.data as Delivered)
            } else if (error instanceof FlowError && error.code === 'RESULT_EXPIRED') {
              this.recover()
            } else {
              throw error
            }
          }
        } else if ((found.recipe || found.dishes?.length) && found.resultId) {
          this.applyRecipe(found as Delivered, pending.action)
        } else {
          this.recover()
        }
        this.pending = undefined
        return
      }
      if (['NOT_ACCEPTED', 'TIMEOUT', 'FAILED', 'CANCELLED'].includes(found.lookupState)) {
        pending.operationId ??= found.operationId
        if (pending.action === 'generate' && ['TIMEOUT', 'FAILED'].includes(found.lookupState)) this.rememberRetry(pending)
        this.pending = undefined
        this.message = messages[found.code || ''] || '暂未取得结果，可再次操作。'
        return
      }
      this.message = '暂时无法核对，请稍后重试。'
    })
  }

  private rememberRetry(pending: Pending) {
    if (pending.operationId) {
      this.retry = {operationId: pending.operationId, recognitionId: String(pending.input.recognitionId),
        items: pending.input.items as string[], diners: Number(pending.input.diners)}
    }
  }

  private applyRecognition(value: Recognition) {
    this.recognition = {id: value.operationId, until: this.now() + 1800000}
    this.version = value.version
    this.retry = undefined
    this.items = [...value.items]
    this.page = 'confirm'
  }

  private applyRecipe(value: Delivered, action?: Action) {
    const dishes = value.dishes?.length ? value.dishes : value.recipe ? [value.recipe] : []
    if (!dishes.length || !value.resultId || value.version === undefined) throw new FlowError('FLOW_CONFLICT')
    if (action === 'replace') {
      const targetId = this.selectedDish?.dishId
      const replaced = targetId ? dishes.findIndex(dish => dish.dishId === targetId) : -1
      if (replaced >= 0) {
        this.selectedIndex = replaced
        this.savedDishes.delete(replaced)
      } else if (dishes[this.selectedIndex]) {
        this.savedDishes.delete(this.selectedIndex)
      } else {
        this.selectedIndex = 0
        this.savedDishes.clear()
      }
    } else {
      this.selectedIndex = 0
      this.savedDishes.clear()
    }
    if (value.diners !== undefined) this.diners = value.diners
    this.version = value.version
    this.result = {...value, recipe: dishes[0], dishes}
    this.awaitingMenu = false
    this.items = [...value.finalItems]
    this.retry = undefined
    this.page = 'recipe'
  }

  add(value: string) {
    if (!this.editable || this.busy || this.pending) return
    const text = value.trim()
    if (!text || Array.from(text).length > 20 || !/[\p{L}\p{N}]/u.test(text) || /[\u0000-\u001f\u007f]/u.test(text)) {
      this.message = '请输入 1–20 字的食材名称。'
    } else if (this.items.includes(text)) {
      this.message = '清单已有该食材。'
    } else if (this.items.length >= 20) {
      this.message = '最多添加 20 项食材。'
    } else {
      this.items = [...this.items, text]
      this.message = ''
    }
    this.publish()
  }

  remove(index: number) {
    if (!this.editable || this.busy || this.pending) return
    this.items = this.items.filter((_, position) => index !== position)
    this.publish()
  }

  recover() {
    if (this.now() >= Date.parse(this.image.expiresAt)) {
      this.leave(messages.IMAGE_EXPIRED)
      return
    }
    const returningFromGeneration = this.awaitingMenu
    this.awaitingMenu = false
    this.page = 'confirm'
    if (!this.editable) {
      this.items = []
      this.message = '清单已失效，可用原图重新识别。'
    } else if (this.result || returningFromGeneration) {
      if (this.result && !returningFromGeneration) this.items = [...this.result.finalItems]
      this.message = '请确认食材后再生成。'
    }
    this.publish()
  }

  save() {
    if (this.busy) return Promise.resolve()
    if (this.pending) return this.check()
    if (!this.result || !this.selectedDish || this.saved) return Promise.resolve()
    const result = this.result
    const index = this.selectedIndex
    const dishId = this.selectedDish.dishId
    return this.run('正在保存', async () => {
      await this.send('PUT', '/saved-recipes/' + result.resultId, dishId ? {dishId} : {})
      this.savedDishes.add(index)
    })
  }

  shown() {
    if (this.page === 'recipe' && (this.awaitingMenu || !this.result)) return
    const event = this.page === 'recipe' && this.result
      ? {kind: 'RECIPE_SHOWN' as const, operationId: this.result.operationId, resultId: this.result.resultId}
      : this.editable && this.recognition
        ? {kind: 'LIST_SHOWN' as const, operationId: this.recognition.id} : undefined
    if (!event || this.reported.has(event.kind)) return
    if (!this.eventQueue.some(prior => prior.kind === event.kind && prior.operationId === event.operationId)) {
      this.eventQueue.push(event)
    }
    if (!this.reporting) void this.report()
  }

  private async report() {
    this.reporting = true
    try {
      while (this.eventQueue.length) {
        const {kind, ...body} = this.eventQueue[0]
        await this.send('PUT', this.flow('events/' + kind), body)
        this.reported.add(kind)
        this.eventQueue.shift()
      }
    } catch {
      // Keep the authorized identifiers in memory for an idempotent retry on the next visible render.
    } finally {
      this.reporting = false
    }
  }
}
