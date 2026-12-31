export type Session = { token: string; expiresAt: string }
export type LoginFailure =
  | 'LOGIN_CODE_INVALID'
  | 'LOGIN_UNAVAILABLE'
  | 'SERVICE_UNAVAILABLE'
  | 'INTERNAL_ACCESS_DENIED'

export class LoginError extends Error {
  constructor(readonly code: LoginFailure, readonly description?: string) {
    super(code)
  }
}

type Reply = { statusCode: number; data: unknown }

export interface LoginTransport {
  wechatCode(): Promise<string>
  postSession(code: string): Promise<Reply>
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null
}

export async function login(transport: LoginTransport): Promise<Session> {
  const code = await transport.wechatCode()
  if (!code) throw new LoginError('LOGIN_CODE_INVALID')
  const reply = await transport.postSession(code)
  const body = reply.data
  if (isObject(body) && typeof body.requestId === 'string' && body.requestId) {
    if (reply.statusCode === 200 && body.code === 'OK' && isObject(body.data)) {
      const { token, expiresAt } = body.data
      if (typeof token === 'string' && token && typeof expiresAt === 'string' &&
          Number.isFinite(Date.parse(expiresAt))) {
        return { token, expiresAt }
      }
    }
    if (reply.statusCode === 401 && body.code === 'LOGIN_CODE_INVALID') {
      throw new LoginError('LOGIN_CODE_INVALID')
    }
    if (reply.statusCode === 403 && body.code === 'INTERNAL_ACCESS_DENIED') {
      throw new LoginError('INTERNAL_ACCESS_DENIED')
    }
    if (reply.statusCode === 503 && body.code === 'LOGIN_UNAVAILABLE') {
      throw new LoginError('LOGIN_UNAVAILABLE')
    }
  }
  throw new LoginError('SERVICE_UNAVAILABLE')
}
