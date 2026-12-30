import { apiBase } from './environment'

export class FlowError extends Error {
  constructor(readonly code: string, readonly operationId?: string, readonly data?: unknown) {
    super(code)
  }
}

type Reply = {statusCode: number; data: unknown}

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
  const reply = await new Promise<Reply>((resolve, reject) => {
    wx.request({
      url: apiBase + path, method, data, timeout,
      header: {Authorization: 'Bearer ' + token, ...(key ? {'Idempotency-Key': key} : {})},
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
  const reply = await new Promise<Reply>((resolve, reject) => {
    wx.uploadFile({
      url: apiBase + '/flows/' + flowId + '/image', filePath: path, name: 'file',
      header: {Authorization: 'Bearer ' + token}, timeout: 30000,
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
