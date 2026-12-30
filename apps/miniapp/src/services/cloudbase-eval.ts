import { evalEnabled, cloudbaseEnvId } from './environment'
import { readModelText, Usage } from '../eval/contract'

export const EVAL_TIMEOUT_MS = 30000
export const MIN_SDK = '3.15.1'
export const HY4_FLASH = 'hy4-flash'
export const DEEPSEEK_FLASH = 'deepseek-v4.1-flash'
export const CONFIG_TEMPLATE = 'apps/miniapp/config/cloudbase-eval.example.json'
export const CONFIG_LOCAL = 'apps/miniapp/config/cloudbase-eval.local.json'

export type Gate = {
  allowed: boolean
  reason: string
  envVersion: string
  sdkVersion: string
  appId: string
}

type CloudModel = {
  generateText: (input: { model: string; messages: { role: string; content: unknown }[] }) => Promise<unknown>
}

type CloudApi = {
  init: (options: { env: string }) => void
  extend?: { AI?: { createModel: (name: string) => CloudModel } }
}

let cloudReady = false

export function compareVersion(left: string, right: string) {
  const a = left.split('.').map(part => Number(part) || 0)
  const b = right.split('.').map(part => Number(part) || 0)
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    const delta = (a[i] || 0) - (b[i] || 0)
    if (delta) return delta
  }
  return 0
}

function account() {
  try {
    return wx.getAccountInfoSync().miniProgram
  } catch {
    return { appId: '', envVersion: '' }
  }
}

function sdkVersion() {
  try {
    const base = typeof wx.getAppBaseInfo === 'function' ? wx.getAppBaseInfo() : undefined
    if (base?.SDKVersion) return base.SDKVersion
  } catch {}
  try {
    return wx.getSystemInfoSync().SDKVersion || ''
  } catch {
    return ''
  }
}

export function readGate(): Gate {
  const mini = account()
  const envVersion = mini.envVersion || ''
  const appId = mini.appId || ''
  const version = sdkVersion()
  if (!evalEnabled) {
    return { allowed: false, reason: '模型验证入口默认关闭。', envVersion, sdkVersion: version, appId }
  }
  if (envVersion !== 'develop' && envVersion !== 'trial') {
    return { allowed: false, reason: '模型验证入口仅在本地开发版和体验版启用。', envVersion, sdkVersion: version, appId }
  }
  if (!cloudbaseEnvId) {
    return {
      allowed: false,
      reason: `缺少云开发环境 ID。请复制 ${CONFIG_TEMPLATE} 为 ${CONFIG_LOCAL}，填写 cloudbaseEnvId 后重新构建。`,
      envVersion, sdkVersion: version, appId
    }
  }
  if (!/^wx[a-f0-9]{16}$/i.test(appId) || appId === 'touristappid') {
    return {
      allowed: false,
      reason: '当前没有真实小程序身份，不能调用成长计划赠送额度。',
      envVersion, sdkVersion: version, appId
    }
  }
  if (!version || compareVersion(version, MIN_SDK) < 0) {
    return {
      allowed: false,
      reason: `基础库需至少 ${MIN_SDK}，当前为 ${version || '未知'}。`,
      envVersion, sdkVersion: version, appId
    }
  }
  try {
    const cloud = prepareCloud()
    if (typeof cloud?.extend?.AI?.createModel !== 'function') {
      return { allowed: false, reason: '当前基础库未提供 wx.cloud.extend.AI。', envVersion, sdkVersion: version, appId }
    }
  } catch (error) {
    const detail = error instanceof Error ? error.message : '未知错误'
    return { allowed: false, reason: `当前基础库未提供 wx.cloud.extend.AI。${detail}`, envVersion, sdkVersion: version, appId }
  }
  return { allowed: true, reason: '', envVersion, sdkVersion: version, appId }
}

function prepareCloud() {
  let cloud: CloudApi | undefined
  try {
    cloud = (wx as unknown as { cloud?: CloudApi }).cloud
  } catch {
    return undefined
  }
  if (!cloud || typeof cloud.init !== 'function' || !cloudbaseEnvId) return cloud
  if (!cloudReady) {
    cloud.init({ env: cloudbaseEnvId })
    cloudReady = true
  }
  return cloud
}

export function initCloud() {
  const gate = readGate()
  if (!gate.allowed) throw new Error(gate.reason)
  const cloud = (wx as unknown as { cloud: CloudApi }).cloud
  if (!cloudReady) {
    cloud.init({ env: cloudbaseEnvId })
    cloudReady = true
  }
  return cloud.extend!.AI!.createModel('cloudbase')
}

export function recognitionPrompt() {
  return '只识别图片中可见的可食用食材。只输出 JSON：{"items":["食材名"]}。不要猜测未见食材，不要输出解释。无食材时 items 为空数组。每项不超过 20 字。'
}

export function recipePrompt(items: string[]) {
  return [
    '根据给定食材生成一道菜，只输出 JSON，不要解释。',
    '结构：{"name":"菜名","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2 个","bring":false}],"steps":[{"text":"步骤","ingredientKeys":["egg"]}]}。',
    '主料 name 必须来自最终清单；非主料只能是盐、食用油、酱油、生抽、老抽、醋、料酒、白糖、淀粉、胡椒粉、花椒、辣椒粉、清水。',
    'amount 必须带单位。steps 必须引用已列 key。',
    `最终清单：${items.join('、')}`
  ].join('')
}

function monotonic() {
  const engine = typeof wx.getPerformance === 'function'
    ? wx.getPerformance() as unknown as { now?: () => number } : undefined
  return typeof engine?.now === 'function' ? engine.now() : Date.now()
}

export type CallRecord = {
  model: string
  elapsedMs: number
  timedOut: boolean
  lateIgnored: boolean
  usage?: Usage
  text?: string
  error?: string
}

export async function generateOnce(modelName: string, content: unknown, timeoutMs = EVAL_TIMEOUT_MS): Promise<CallRecord> {
  const started = monotonic()
  const model = initCloud()
  let settled = false
  const work = model.generateText({
    model: modelName,
    messages: [{ role: 'user', content }]
  }).then(response => {
    const elapsedMs = Math.ceil(monotonic() - started)
    if (settled) return { model: modelName, elapsedMs, timedOut: elapsedMs >= timeoutMs, lateIgnored: true }
    const parsed = readModelText(response)
    return { model: modelName, elapsedMs, timedOut: false, lateIgnored: false, usage: parsed.usage, text: parsed.text }
  }).catch(error => {
    const elapsedMs = Math.ceil(monotonic() - started)
    if (settled) return { model: modelName, elapsedMs, timedOut: elapsedMs >= timeoutMs, lateIgnored: true }
    return { model: modelName, elapsedMs, timedOut: false, lateIgnored: false, error: error instanceof Error ? error.message : 'CALL_FAILED' }
  })

  const timeout = new Promise<CallRecord>(resolve => {
    setTimeout(() => {
      if (settled) return
      settled = true
      resolve({ model: modelName, elapsedMs: timeoutMs, timedOut: true, lateIgnored: true })
    }, timeoutMs)
  })

  const result = await Promise.race([work, timeout])
  settled = true
  return result
}

export function readImageDataUrl(filePath: string): Promise<string> {
  const lower = filePath.toLowerCase()
  const mime = lower.endsWith('.png') ? 'image/png' : 'image/jpeg'
  return new Promise((resolve, reject) => {
    wx.getFileSystemManager().readFile({
      filePath,
      encoding: 'base64',
      success: result => {
        const data = typeof result.data === 'string' ? result.data : ''
        if (!data) {
          reject(new Error('IMAGE_READ_FAILED'))
          return
        }
        resolve(`data:${mime};base64,${data}`)
      },
      fail: () => reject(new Error('IMAGE_READ_FAILED'))
    })
  })
}

export function safeLog(record: Record<string, unknown>) {
  const copy = { ...record }
  delete copy.image
  delete copy.dataUrl
  delete copy.base64
  delete copy.token
  delete copy.env
  console.log('[eval]', copy)
}
