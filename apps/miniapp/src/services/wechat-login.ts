import { apiBase, localLoginCode } from './environment'
import { LoginError, LoginTransport } from './session-api'

export const wechatLogin: LoginTransport = {
  wechatCode() {
    if (localLoginCode) return Promise.resolve(localLoginCode)
    return new Promise((resolve, reject) => {
      if (!apiBase) {
        reject(new LoginError('SERVICE_UNAVAILABLE'))
        return
      }
      wx.login({
        success: result => resolve(result.code),
        fail: () => reject(new LoginError('LOGIN_UNAVAILABLE'))
      })
    })
  },
  postSession(code) {
    return new Promise((resolve, reject) => {
      wx.request({
        url: `${apiBase}/sessions`,
        method: 'POST',
        header: { 'content-type': 'application/json' },
        data: { code },
        timeout: 8000,
        success: resolve,
        fail: () => reject(new LoginError('LOGIN_UNAVAILABLE'))
      })
    })
  }
}
