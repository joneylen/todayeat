import { LoginError, Session } from '../services/session-api'

export type EntryStatus = 'loading' | 'failed' | 'denied' | 'ready'
export type EntryState = { status: EntryStatus; title: string; description: string }

export class SessionState {
  private session?: Session
  private pending?: Promise<EntryState>
  private entry: EntryState

  constructor(private readonly issue: () => Promise<Session>, private readonly now = Date.now,
      private readonly testAccess = false) {
    this.entry = this.loading()
  }

  current(): EntryState {
    return this.entry
  }

  active(): Session | undefined {
    return this.session && Date.parse(this.session.expiresAt) > this.now() ? this.session : undefined
  }

  invalidate() {
    this.session = undefined
  }

  login(): Promise<EntryState> {
    if (this.pending) return this.pending
    if (this.active()) return Promise.resolve(this.entry)
    this.session = undefined
    this.entry = this.loading()
    this.pending = this.establish().finally(() => { this.pending = undefined })
    return this.pending
  }

  private async establish(): Promise<EntryState> {
    try {
      const session = await this.issue()
      if (Date.parse(session.expiresAt) <= this.now()) throw new LoginError('LOGIN_CODE_INVALID')
      this.session = session
      this.entry = { status: 'ready', title: '今天吃啥', description: '拍下手边的食材，或从相册选一张。' }
    } catch (error) {
      if (error instanceof LoginError && error.code === 'INTERNAL_ACCESS_DENIED') {
        this.entry = { status: 'denied', title: '暂未获得内测资格', description: '仅向受邀账户开放。' }
      } else if (this.testAccess) {
        this.entry = {
          status: 'ready',
          title: '今天吃啥',
          description: '暂时无法连接局域网测试会话，请确认手机与电脑在同一网络后重试。'
        }
      } else {
        const invalid = error instanceof LoginError && error.code === 'LOGIN_CODE_INVALID'
        this.entry = {
          status: 'failed',
          title: '登录失败',
          description: (error instanceof LoginError && error.description) ||
            (invalid ? '登录已失效，请重新登录。' : '暂时无法登录，请稍后重试。')
        }
      }
    }
    return this.entry
  }

  private loading(): EntryState {
    return this.testAccess
      ? { status: 'ready', title: '今天吃啥', description: '拍下手边的食材，或从相册选一张。' }
      : { status: 'loading', title: '正在登录', description: '' }
  }
}
