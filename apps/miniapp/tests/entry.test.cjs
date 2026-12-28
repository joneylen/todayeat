const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { test } = require('node:test')

test('入口只在登录并获准后允许拍照或选图，取消与切后台保留草稿', async () => {
  const entryPath = require.resolve('../miniprogram/pages/entry/index.js')
  const endpoint = require('../miniprogram/services/environment.js')
  const oldBase = endpoint.apiBase
  endpoint.apiBase = 'https://fixture.invalid/api/v1'
  const native = {}
  const next = [{ statusCode: 401, code: 'LOGIN_CODE_INVALID' },
    { statusCode: 200, code: 'OK', data: { token: 'fixture-token', expiresAt: '2099-01-01T00:00:00Z' } }]
  let credentials = 0
  global.Page = page => Object.assign(native, page, {
    data: { ...page.data },
    setData(update) { Object.assign(this.data, update) }
  })
  let chooser
  global.wx = {
    login({ success }) { success({ code: `fixture-${++credentials}` }) },
    request({ url, method, data, success }) {
      assert.equal(url, 'https://fixture.invalid/api/v1/sessions')
      assert.equal(method, 'POST')
      assert.deepEqual(data, { code: `fixture-${credentials}` })
      const { statusCode, ...body } = next.shift()
      success({ statusCode, data: { ...body, requestId: 'fixture-request' } })
    },
    chooseMedia(options) { chooser = options }
  }

  try {
    require(entryPath)
    native.takePhoto()
    assert.equal(chooser, undefined)
    await native.signIn()
    assert.equal(native.data.status, 'failed')
    native.chooseAlbum()
    assert.equal(chooser, undefined)
    await native.signIn()
    assert.equal(native.data.status, 'ready')
    native.takePhoto()
    assert.deepEqual(chooser.sourceType, ['camera'])
    chooser.success({ tempFiles: [{ tempFilePath: 'wxfile://fixture.jpg' }] })
    chooser.complete()
    native.onShow()
    assert.equal(credentials, 2)
    assert.equal(native.data.imagePath, 'wxfile://fixture.jpg')
    native.chooseAlbum()
    assert.deepEqual(chooser.sourceType, ['album'])
    chooser.fail({ errMsg: 'chooseMedia:fail cancel' })
    chooser.complete()
    assert.equal(native.data.selectionMessage, '')
    assert.equal(native.data.imagePath, 'wxfile://fixture.jpg')
    native.takePhoto()
    chooser.fail({ errMsg: 'chooseMedia:fail auth denied' })
    chooser.complete()
    assert.equal(native.data.showSettings, true)
    const markup = fs.readFileSync(path.join(path.dirname(entryPath), 'index.wxml'), 'utf8')
    assert.match(markup, /wx:if="{{status === 'ready'}}"[\s\S]*bindtap="takePhoto"[\s\S]*bindtap="chooseAlbum"/)
  } finally {
    endpoint.apiBase = oldBase
    delete global.Page
    delete global.wx
  }
})
