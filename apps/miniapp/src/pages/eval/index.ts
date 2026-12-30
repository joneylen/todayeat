import { INGREDIENT_CASES, PHOTO_CASES } from '../../eval/cases'
import { parseRecognition, parseRecipe, scoreRecognition } from '../../eval/contract'
import {
  DEEPSEEK_FLASH, EVAL_TIMEOUT_MS, HY4_FLASH, generateOnce, readGate, readImageDataUrl,
  recipePrompt, recognitionPrompt, safeLog
} from '../../services/cloudbase-eval'

type SampleRow = {
  sampleId: string
  model: string
  kind: 'recognize' | 'recipe'
  status: '未测' | '合格' | '不合格' | '超时' | '失败'
  elapsedMs: number | '未测'
  missed: string[]
  extra: string[]
  firstQualified: boolean | '未测'
  usage: string
}

function emptyRows(): SampleRow[] {
  const photos: SampleRow[] = PHOTO_CASES.map(item => ({
    sampleId: item.id, model: HY4_FLASH, kind: 'recognize', status: '未测',
    elapsedMs: '未测', missed: [], extra: [], firstQualified: '未测', usage: '未测'
  }))
  const recipes: SampleRow[] = []
  for (const item of INGREDIENT_CASES) {
    for (const model of [HY4_FLASH, DEEPSEEK_FLASH]) {
      recipes.push({
        sampleId: item.id, model, kind: 'recipe', status: '未测',
        elapsedMs: '未测', missed: [], extra: [], firstQualified: '未测', usage: '未测'
      })
    }
  }
  return photos.concat(recipes)
}

Page({
  data: {
    allowed: false,
    reason: '正在检查验证入口。',
    photoIndex: 0,
    recipeIndex: 0,
    photoCases: PHOTO_CASES,
    recipeCases: INGREDIENT_CASES,
    photoTitle: PHOTO_CASES[0].title,
    photoPath: PHOTO_CASES[0].file,
    photoLabels: PHOTO_CASES[0].labels.join('、') || '无',
    recipeItems: INGREDIENT_CASES[0].items.join('、'),
    busy: '',
    message: '',
    recognized: '',
    hyRecipe: '',
    dsRecipe: '',
    report: '',
    rows: emptyRows()
  },

  refreshGate() {
    try {
      const gate = readGate()
      this.setData({ allowed: gate.allowed, reason: gate.reason || '验证入口已启用，仅记录本机结果。' })
    } catch (error) {
      this.setData({ allowed: false, reason: error instanceof Error ? error.message : '验证入口检查失败。' })
    }
    this.refreshReport()
  },

  onLoad() {
    this.refreshGate()
  },

  onShow() {
    this.refreshGate()
  },

  pickPhoto(event: WechatMiniprogram.TouchEvent) {
    const photoIndex = Number(event.currentTarget.dataset.index)
    const photo = PHOTO_CASES[photoIndex]
    if (!photo) return
    this.setData({
      photoIndex,
      photoTitle: photo.title,
      photoPath: photo.file,
      photoLabels: photo.labels.join('、') || '无',
      recognized: '',
      message: ''
    })
  },

  pickRecipe(event: WechatMiniprogram.TouchEvent) {
    const recipeIndex = Number(event.currentTarget.dataset.index)
    const recipe = INGREDIENT_CASES[recipeIndex]
    if (!recipe) return
    this.setData({ recipeIndex, recipeItems: recipe.items.join('、'), hyRecipe: '', dsRecipe: '', message: '' })
  },

  updateRow(sampleId: string, model: string, kind: SampleRow['kind'], patch: Partial<SampleRow>) {
    const rows = this.data.rows.map(row =>
      row.sampleId === sampleId && row.model === model && row.kind === kind ? { ...row, ...patch } : row)
    this.setData({ rows })
    this.refreshReport()
  },

  refreshReport() {
    const rows = this.data.rows
    const recognize = rows.filter(row => row.kind === 'recognize')
    const recipes = rows.filter(row => row.kind === 'recipe')
    const measured = (list: SampleRow[]) => list.filter(row => row.status !== '未测')
    const qualified = (list: SampleRow[]) => list.filter(row => row.firstQualified === true).length
    const summary = {
      note: '模拟值不得写入本表。未测与零分开记录。usage 仅为辅助，实际抵扣以控制台成长计划余额或用量前后变化为准。',
      timeoutMs: EVAL_TIMEOUT_MS,
      recognize: {
        model: HY4_FLASH,
        measured: measured(recognize).length,
        denominator: recognize.length,
        firstQualified: measured(recognize).length ? qualified(recognize) : '未测',
        untested: recognize.filter(row => row.status === '未测').length
      },
      recipe: [HY4_FLASH, DEEPSEEK_FLASH].map(model => {
        const list = recipes.filter(row => row.model === model)
        return {
          model,
          measured: measured(list).length,
          denominator: list.length,
          firstQualified: measured(list).length ? qualified(list) : '未测',
          untested: list.filter(row => row.status === '未测').length
        }
      }),
      rows
    }
    this.setData({ report: JSON.stringify(summary, null, 2) })
  },

  async recognizePhoto() {
    if (!this.data.allowed || this.data.busy) return
    const photo = PHOTO_CASES[this.data.photoIndex]
    this.setData({ busy: '正在识别', message: '', recognized: '' })
    const started = Date.now()
    try {
      const dataUrl = await readImageDataUrl(photo.file)
      const call = await generateOnce(HY4_FLASH, [
        { type: 'text', text: recognitionPrompt() },
        { type: 'image_url', image_url: { url: dataUrl } }
      ])
      const elapsedMs = Math.ceil(Date.now() - started)
      if (call.timedOut) {
        this.updateRow(photo.id, HY4_FLASH, 'recognize', {
          status: '超时', elapsedMs, firstQualified: false, usage: call.usage ? JSON.stringify(call.usage) : '未返回'
        })
        this.setData({ message: '识别超时，已忽略迟到结果。' })
        safeLog({ sampleId: photo.id, model: HY4_FLASH, kind: 'recognize', status: '超时', elapsedMs })
        return
      }
      if (call.error || !call.text) {
        this.updateRow(photo.id, HY4_FLASH, 'recognize', {
          status: '失败', elapsedMs, firstQualified: false, usage: call.usage ? JSON.stringify(call.usage) : '未返回'
        })
        this.setData({ message: '识别失败。' })
        safeLog({ sampleId: photo.id, model: HY4_FLASH, kind: 'recognize', status: '失败', elapsedMs })
        return
      }
      try {
        const items = parseRecognition(call.text)
        const score = scoreRecognition(photo.labels, items)
        this.updateRow(photo.id, HY4_FLASH, 'recognize', {
          status: '合格', elapsedMs, missed: score.missed, extra: score.extra, firstQualified: true,
          usage: call.usage ? JSON.stringify(call.usage) : '未返回'
        })
        this.setData({
          recognized: items.join('、') || '空清单',
          message: `漏识别：${score.missed.join('、') || '无'}；误识别：${score.extra.join('、') || '无'}`
        })
        safeLog({ sampleId: photo.id, model: HY4_FLASH, kind: 'recognize', status: '合格', elapsedMs, missed: score.missed, extra: score.extra })
      } catch {
        this.updateRow(photo.id, HY4_FLASH, 'recognize', {
          status: '不合格', elapsedMs, firstQualified: false, usage: call.usage ? JSON.stringify(call.usage) : '未返回'
        })
        this.setData({ message: '首次输出未通过识别契约。' })
        safeLog({ sampleId: photo.id, model: HY4_FLASH, kind: 'recognize', status: '不合格', elapsedMs })
      }
    } catch (error) {
      this.setData({ message: error instanceof Error ? error.message : '识别失败。' })
    } finally {
      this.setData({ busy: '' })
    }
  },

  async generateRecipes() {
    if (!this.data.allowed || this.data.busy) return
    const recipe = INGREDIENT_CASES[this.data.recipeIndex]
    this.setData({ busy: '正在对照生成', message: '', hyRecipe: '', dsRecipe: '' })
    try {
      const hy = await this.runRecipe(recipe.id, HY4_FLASH, recipe.items)
      const ds = await this.runRecipe(recipe.id, DEEPSEEK_FLASH, recipe.items)
      this.setData({
        hyRecipe: hy,
        dsRecipe: ds,
        message: '两模型使用完全相同的食材输入。'
      })
    } finally {
      this.setData({ busy: '' })
    }
  },

  async runRecipe(sampleId: string, model: string, items: string[]) {
    const started = Date.now()
    const call = await generateOnce(model, recipePrompt(items))
    const elapsedMs = Math.ceil(Date.now() - started)
    if (call.timedOut) {
      this.updateRow(sampleId, model, 'recipe', {
        status: '超时', elapsedMs, firstQualified: false, usage: call.usage ? JSON.stringify(call.usage) : '未返回'
      })
      safeLog({ sampleId, model, kind: 'recipe', status: '超时', elapsedMs })
      return '超时，已忽略迟到结果。'
    }
    if (call.error || !call.text) {
      this.updateRow(sampleId, model, 'recipe', {
        status: '失败', elapsedMs, firstQualified: false, usage: call.usage ? JSON.stringify(call.usage) : '未返回'
      })
      safeLog({ sampleId, model, kind: 'recipe', status: '失败', elapsedMs })
      return '生成失败。'
    }
    try {
      const parsed = parseRecipe(call.text, items)
      this.updateRow(sampleId, model, 'recipe', {
        status: '合格', elapsedMs, firstQualified: true, usage: call.usage ? JSON.stringify(call.usage) : '未返回'
      })
      safeLog({ sampleId, model, kind: 'recipe', status: '合格', elapsedMs })
      return parsed.name
    } catch {
      this.updateRow(sampleId, model, 'recipe', {
        status: '不合格', elapsedMs, firstQualified: false, usage: call.usage ? JSON.stringify(call.usage) : '未返回'
      })
      safeLog({ sampleId, model, kind: 'recipe', status: '不合格', elapsedMs })
      return '首次输出未通过菜谱契约。'
    }
  }
})
