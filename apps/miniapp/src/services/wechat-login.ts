import { apiBase, localLoginCode } from './environment'
import { LoginError, LoginTransport } from './session-api'

export const wechatLogin: LoginTransport = {
  wechatCode() {
    if (localLoginCode) {
      const loopback = /^http:\/\/127\.0\.0\.1:\d+\/api\/v1$/.test(apiBase) &&
        ['local-approved', 'local-denied'].includes(localLoginCode)
      const phone = /^http:\/\/192\.168\.\d{1,3}\.\d{1,3}:\d+\/api\/v1$/.test(apiBase) &&
        localLoginCode === 'local-phone-preview'
      return loopback || phone ? Promise.resolve(localLoginCode)
        : Promise.reject(new LoginError('SERVICE_UNAVAILABLE'))
    }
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
