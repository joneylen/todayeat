import { apiBase, cloudbaseEnvId, cloudRunEnabled, cloudRunEnvId, cloudRunService } from './environment'

export class FlowError extends Error {
  constructor(readonly code: string, readonly operationId?: string, readonly data?: unknown) {
    super(code)
  }
}

type Reply = {statusCode: number; data: unknown}

// wx.cloud.callContainer rejects timeouts above 15 seconds as invalid.
const CONTAINER_TIMEOUT_LIMIT = 15000
let cloudInitialized = false

export function cloudRunActive(): boolean {
  return cloudRunEnabled && Boolean(cloudRunEnvId && cloudRunService)
}

type CloudApi = {
  init: (options?: { env?: string }) => void
  callContainer: (options: Record<string, unknown>) => Promise<Reply>
  uploadFile?: (options: Record<string, unknown>) => Promise<{ fileID?: string }>
}

function cloudContainer(): CloudApi {
  const api = (wx as unknown as { cloud?: CloudApi }).cloud
  if (!api || typeof api.init !== 'function' || typeof api.callContainer !== 'function') {
    throw new FlowError('SERVICE_UNAVAILABLE')
  }
  if (!cloudInitialized) {
    api.init(cloudbaseEnvId ? { env: cloudbaseEnvId } : undefined)
    cloudInitialized = true
  }
  return api
}

function uploadCloudFile(flowId: string, path: string): Promise<string> {
  const api = cloudContainer()
  if (typeof api.uploadFile !== 'function') throw new FlowError('SERVICE_UNAVAILABLE')
  const match = /\.(png|jpe?g)(?:[?#].*)?$/i.exec(path)
  const ext = match ? match[1].toLowerCase() : 'jpg'
  const cloudPath = 'todayeat-uploads/' + flowId + '-' + Date.now() + '.' + ext
  return api.uploadFile({
    cloudPath,
    filePath: path,
    config: { env: cloudRunEnvId }
  }).then(result => {
    if (!result || typeof result.fileID !== 'string' || !result.fileID) throw new FlowError('UPLOAD_FAILED')
    return result.fileID
  }, error => {
    if (error instanceof FlowError) throw error
    throw new FlowError('UPLOAD_FAILED')
  })
}

function containerError(error: unknown): FlowError {
  const detail = error && typeof error === 'object' && 'errMsg' in error && typeof error.errMsg === 'string'
    ? error.errMsg : String(error)
  return new FlowError(/timeout|102002/i.test(detail) ? 'TIMEOUT' : 'NETWORK')
}

export function callContainer(options: {
  path: string
  method: 'GET' | 'POST' | 'PUT'
  data?: unknown
  header?: Record<string, string>
  timeout?: number
}): Promise<Reply> {
  const api = cloudContainer()
  const timeout = options.timeout ?? 30000
  const call = api.callContainer({
    config: { env: cloudRunEnvId },
    path: '/api/v1' + options.path,
    method: options.method,
    ...(options.data === undefined ? {} : { data: options.data }),
    header: {
      'content-type': 'application/json',
      ...(options.header || {}),
      'X-WX-SERVICE': cloudRunService
    },
    timeout: Math.min(timeout, CONTAINER_TIMEOUT_LIMIT)
  }).catch(error => { throw containerError(error) })
  if (timeout <= CONTAINER_TIMEOUT_LIMIT) return call
  let timer: ReturnType<typeof setTimeout> | undefined
  return Promise.race([
    call,
    new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new FlowError('TIMEOUT')), timeout)
    })
  ]).finally(() => {
    if (timer !== undefined) clearTimeout(timer)
  })
}

function unwrap<T>(reply: Reply): T {
  let body = reply.data
  if (typeof body === 'string') {
    try { body = JSON.parse(body) } catch { throw new FlowError('SERVICE_UNAVAILABLE') }
  }
  const envelope = body as {code?: string; operationId?: string; data?: T} | undefined
  if (reply.statusCode === 200 && envelope?.code === 'OK' && envelope.data) return envelope.data
  throw new FlowError(envelope?.code || 'SERVICE_UNAVAILABLE', envelope?.operationId, envelope?.data)
}

export async function request<T>(token: string, method: 'GET' | 'POST' | 'PUT', path: string,
                                 data?: Record<string, unknown>, key?: string, timeout = 30000): Promise<T> {
  const header = {Authorization: 'Bearer ' + token, ...(key ? {'Idempotency-Key': key} : {})}
  const reply = cloudRunActive()
    ? await callContainer({path, method, data, header, timeout})
    : await new Promise<Reply>((resolve, reject) => {
      wx.request({
        url: apiBase + path, method, data, timeout, header,
        success: resolve, fail: error => reject(new FlowError(/timeout/i.test(error.errMsg) ? 'TIMEOUT' : 'NETWORK'))
      })
    })
  return unwrap<T>(reply)
}

export type Uploaded = {flowId: string; version: number; expiresAt: string}

export async function upload(token: string, flowId: string, path: string, previousFlowId?: string,
                             started?: () => void): Promise<Uploaded> {
  await request(token, 'PUT', '/flows/' + flowId + '/events/UPLOAD_START',
    previousFlowId ? {previousFlowId} : {})
  started?.()
  if (cloudRunActive()) {
    // callContainer has no filePath/multipart support and caps request bodies at 100 KiB;
    // upload the original to Cloud Run object storage and send only its fileID to the backend.
    const fileId = await uploadCloudFile(flowId, path)
    const reply = await callContainer({
      path: '/flows/' + flowId + '/image', method: 'POST', data: { fileId },
      header: { Authorization: 'Bearer ' + token }, timeout: 30000
    })
    return unwrap<Uploaded>(reply)
  }
  const reply = await new Promise<Reply>((resolve, reject) => {
    wx.uploadFile({
      url: apiBase + '/flows/' + flowId + '/image', filePath: path, name: 'file',
      header: { Authorization: 'Bearer ' + token }, timeout: 30000,
      success: resolve, fail: () => reject(new FlowError('UPLOAD_FAILED'))
    })
  })
  return unwrap<Uploaded>(reply)
}

export function newId(): Promise<string> {
  return new Promise((resolve, reject) => {
    wx.getRandomValues({
      length: 16,
      success: ({randomValues}) => {
        const bytes = new Uint8Array(randomValues)
        bytes[6] = (bytes[6] & 15) | 64
        bytes[8] = (bytes[8] & 63) | 128
        const hex = Array.from(bytes, value => value.toString(16).padStart(2, '0')).join('')
        resolve([hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-'))
      },
      fail: () => reject(new FlowError('SERVICE_UNAVAILABLE'))
    })
  })
}
