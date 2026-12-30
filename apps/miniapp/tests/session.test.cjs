const assert = require('node:assert/strict')
const { test } = require('node:test')
const output = process.env.TODAYEAT_MINIAPP_OUTPUT ?? 'target/test'
const { login, LoginError } = require(`../${output}/services/session-api.js`)
const { SessionState } = require(`../${output}/state/session.js`)

const NOW = Date.parse('2026-12-28T00:00:00Z')
const session = { token: 'synthetic-session', expiresAt: '2026-12-29T00:00:00Z' }

function fakeWechat(replies) {
  let codes = 0
  return {
    wechatCode: async () => `code-${++codes}`,
    postSession: async code => {
      const [expectedCode, reply] = replies.shift()
      assert.equal(code, expectedCode)
      return reply
    }
  }
}

function reply(statusCode, code, data) {
  return { statusCode, data: { code, requestId: 'synthetic-request', data } }
}

test('登录失败停留入口，重试取新 code，成功进入选图', async () => {
  const transport = fakeWechat([
    ['code-1', reply(401, 'LOGIN_CODE_INVALID')],
    ['code-2', reply(200, 'OK', session)]
  ])
  const state = new SessionState(() => login(transport), () => NOW)
  assert.equal(state.current().status, 'loading')
  assert.equal((await state.login()).status, 'failed')
  assert.equal(state.active(), undefined)
  assert.equal((await state.login()).status, 'ready')
  assert.deepEqual(state.active(), session)
})

test('403 单独进入未准入，服务异常或错误响应形状仍可重试', async () => {
  const transport = fakeWechat([
    ['code-1', reply(403, 'INTERNAL_ACCESS_DENIED')],
    ['code-2', reply(503, 'LOGIN_UNAVAILABLE')],
    ['code-3', reply(200, 'OK', { token: 'invalid-response' })]
  ])
  const state = new SessionState(() => login(transport), () => NOW)
  assert.deepEqual(await state.login(), {
    status: 'denied', title: '暂未获得内测资格', description: '仅向受邀账户开放。'
  })
  assert.equal(state.active(), undefined)
  assert.equal((await state.login()).status, 'failed')
  assert.equal((await state.login()).status, 'failed')
})

test('重复点击复用在途登录，24 小时边界重新登录，冷启动没有会话', async () => {
  let now = NOW
  let issued = 0
  let finish
  const state = new SessionState(() => {
    issued++
    return new Promise(resolve => { finish = resolve })
  }, () => now)
  const first = state.login()
  assert.equal(first, state.login())
  finish(session)
  await first
  now = Date.parse(session.expiresAt) - 1
  assert.equal((await state.login()).status, 'ready')
  assert.equal(issued, 1)
  now++
  assert.equal(state.active(), undefined)
  const renew = state.login()
  finish({ ...session, expiresAt: '2026-12-30T00:00:00Z' })
  assert.equal((await renew).status, 'ready')
  assert.equal(issued, 2)
  const cold = new SessionState(() => Promise.reject(new LoginError('LOGIN_UNAVAILABLE')), () => now)
  assert.equal(cold.active(), undefined)
  assert.equal(cold.current().status, 'loading')
})

test('预览会话失败仍留在拍照页，不进入微信登录失败', async () => {
  const state = new SessionState(() => Promise.reject(new LoginError('LOGIN_UNAVAILABLE')), () => NOW, true)
  assert.equal(state.current().status, 'ready')
  const failed = await state.login()
  assert.equal(failed.status, 'ready')
  assert.equal(failed.title, '今天吃啥')
  assert.match(failed.description, /局域网测试会话/)
  assert.equal(state.active(), undefined)
})
