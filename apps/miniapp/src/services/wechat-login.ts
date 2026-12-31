import { apiBase, localLoginCode } from './environment'
import { callContainer, cloudRunActive } from './flow-api'
import { LoginError, LoginTransport } from './session-api'

export const wechatLogin: LoginTransport = {
  wechatCode() {
    const cloud = cloudRunActive()
    if (!cloud && localLoginCode) {
      const loopback = /^http:\/\/127\.0\.0\.1:\d+\/api\/v1$/.test(apiBase) &&
        ['local-approved', 'local-denied'].includes(localLoginCode)
      const phone = /^http:\/\/192\.168\.\d{1,3}\.\d{1,3}:\d+\/api\/v1$/.test(apiBase) &&
        localLoginCode === 'local-phone-preview'
      return loopback || phone ? Promise.resolve(localLoginCode)
        : Promise.reject(new LoginError('SERVICE_UNAVAILABLE'))
    }
    return new Promise((resolve, reject) => {
      if (!cloud && !apiBase) {
        reject(new LoginError('SERVICE_UNAVAILABLE'))
        return
      }
      wx.login({
        success: result => resolve(result.code),
        fail: () => reject(new LoginError('LOGIN_UNAVAILABLE', cloud ? '微信暂时无法提供登录码，请重试。' : undefined))
      })
    })
  },
  async postSession(code) {
    if (cloudRunActive()) {
      try {
        const reply = await callContainer({
          path: '/sessions', method: 'POST', data: { code },
          header: { 'content-type': 'application/json' }, timeout: 8000
        })
        if (reply.statusCode !== 200) console.warn('云托管登录接口响应 HTTP', reply.statusCode)
        return reply
      } catch {
        throw new LoginError('LOGIN_UNAVAILABLE', '云托管登录请求未收到响应，请重试。')
      }
    }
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
