import { cloudbaseBusinessEnabled, cloudbaseEnvId, cloudbaseFunctionName } from './environment'
import { FlowError } from './flow-api'

export type ModelTask = {
  taskId: string
  operationId: string
  attemptId: string
  kind: string
  model: string
  inputDigest: string
  expiresAt: number
  appId: string
  signature: string
  items?: string[]
  context?: {items: string[]; mode: 'MENU' | 'REPLACE' | 'MENU_REFRESH'; diners: number;
    minDishes?: number; maxDishes?: number; sourceResultId?: string; replaceDishId?: string;
    replaceDish?: {dishId: string; name: string}; otherDishNames?: string[]; previousDishNames?: string[]}
}

export type GalleryTask = {key: string; kind: 'INGREDIENT' | 'RECIPE'; name: string; lookupName?: string;
  expires: number; signature: string}
export type GalleryReceipt = {fileId: string; requestId: string; elapsedMs: number; signature: string}

type CloudApi = {
  init: (options: { env: string }) => void
  callFunction: (options: { name: string; data: Record<string, unknown> }) => Promise<{ result?: unknown }>
  getTempFileURL?: (options: { fileList: string[] }) => Promise<{
    fileList: Array<{fileID: string; tempFileURL: string; status: number}>
  }>
  CDN?: (options: { type: 'filePath'; filePath: string }) => unknown
}

// Leave space for the task envelope and base64 expansion on mobile clients.
const INLINE_IMAGE_BYTES = 96 * 1024
const TASK_MODELS: Record<string, string> = {
  RECOGNIZE: 'hy4-flash',
  GENERATE: 'deepseek-v4.1-flash',
  RETRY: 'deepseek-v4.1-flash',
  REPLACE: 'deepseek-v4.1-flash'
}
let cloudReady = false

function cloud(): CloudApi {
  const api = (wx as unknown as { cloud?: CloudApi }).cloud
  if (!cloudbaseBusinessEnabled || !cloudbaseEnvId || !cloudbaseFunctionName) {
    throw new FlowError('SERVICE_UNAVAILABLE')
  }
  if (!api || typeof api.init !== 'function' || typeof api.callFunction !== 'function') {
    throw new FlowError('SERVICE_UNAVAILABLE')
  }
  if (!cloudReady) {
    api.init({ env: cloudbaseEnvId })
    cloudReady = true
  }
  return api
}

export async function galleryFileUrls(fileIds: string[]): Promise<Map<string, string>> {
  const api = cloud()
  if (!api.getTempFileURL) return new Map()
  const fileList = Array.from(new Set(fileIds)).filter(id => typeof id === 'string'
    && id.startsWith('cloud://' + cloudbaseEnvId + '.')
    && /\/todayeat-gallery\/[0-9a-f]{64}(?:-r1|-auto)?\.(png|jpg)$/.test(id))
  if (!fileList.length) return new Map()
  const reply = await api.getTempFileURL({fileList})
  return new Map(reply.fileList.filter(file => file.status === 0 && fileList.includes(file.fileID)
    && /^https:\/\//.test(file.tempFileURL)).map(file => [file.fileID, file.tempFileURL]))
}

export async function acquireGalleryPhoto(ticket: GalleryTask): Promise<GalleryReceipt | undefined> {
  const reply = await cloud().callFunction({name: 'todayeatGallery', data: {mode: 'auto', ticket}})
  const result = reply.result as {ok?: boolean; receipt?: GalleryReceipt} | undefined
  return result?.ok === true ? result.receipt : undefined
}

function readBase64(filePath: string): Promise<string> {
  return new Promise((resolve, reject) => {
    wx.getFileSystemManager().readFile({
      filePath,
      encoding: 'base64',
      success: result => {
        const data = typeof result.data === 'string' ? result.data : ''
        if (!data) reject(new FlowError('RECOGNITION_FAILED'))
        else resolve(data)
      },
      fail: () => reject(new FlowError('RECOGNITION_FAILED'))
    })
  })
}

function fileSize(filePath: string): Promise<number> {
  return new Promise((resolve, reject) => {
    wx.getFileSystemManager().stat({
      path: filePath,
      success: ({ stats }) => {
        if (Array.isArray(stats) || !(stats.size > 0)) reject(new FlowError('RECOGNITION_FAILED'))
        else resolve(stats.size)
      },
      fail: () => reject(new FlowError('RECOGNITION_FAILED'))
    })
  })
}

export async function runModelTask(task: ModelTask, imagePath: string, timeoutMs: number): Promise<Record<string, unknown>> {
  if (!cloudbaseBusinessEnabled) throw new FlowError('SERVICE_UNAVAILABLE')
  const expectedModel = TASK_MODELS[task.kind]
  if (!expectedModel || task.model !== expectedModel) throw new FlowError('INVALID_INPUT')
  const started = Date.now()
  const api = cloud()
  const data: Record<string, unknown> = { task }
  if (task.kind === 'RECOGNIZE') {
    if (!imagePath) throw new FlowError('IMAGE_EXPIRED')
    if (await fileSize(imagePath) >= INLINE_IMAGE_BYTES) {
      if (typeof api.CDN !== 'function') throw new FlowError('SERVICE_UNAVAILABLE')
      data.imageUrl = api.CDN({ type: 'filePath', filePath: imagePath })
    } else {
      data.imageBase64 = await readBase64(imagePath)
    }
  } else if (task.context) {
    data.context = task.context
  } else {
    data.items = task.items || []
  }
  const remaining = timeoutMs - (Date.now() - started)
  if (remaining <= 0) throw new FlowError('TIMEOUT')
  let timeout: ReturnType<typeof setTimeout> | undefined
  const called = api.callFunction({ name: cloudbaseFunctionName, data })
  const timer = new Promise<never>((_, reject) => {
    timeout = setTimeout(() => reject(new FlowError('TIMEOUT')), remaining)
  })
  const reply = await Promise.race([called, timer]).finally(() => {
    if (timeout !== undefined) clearTimeout(timeout)
  })
  const result = reply && typeof reply === 'object' ? (reply as { result?: { ok?: boolean; code?: string; result?: Record<string, unknown> } }).result : undefined
  if (!result || result.ok !== true || !result.result) {
    const code = result?.code === 'TIMEOUT' ? 'TIMEOUT' : result?.code === 'BAD_SIGNATURE' ? 'INVALID_INPUT' : 'SERVICE_UNAVAILABLE'
    throw new FlowError(code)
  }
  return result.result
}
