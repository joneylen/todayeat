const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { test } = require('node:test')
const output = process.env.TODAYEAT_MINIAPP_OUTPUT ?? 'target/test'

test('入口只在登录并获准后允许拍照或选图，取消与切后台保留草稿', async () => {
  const entryPath = require.resolve(`../${output}/pages/entry/index.js`)
  const endpoint = require(`../${output}/services/environment.js`)
  const oldBase = endpoint.apiBase
  const oldCode = endpoint.localLoginCode
  endpoint.apiBase = 'https://fixture.invalid/api/v1'
  endpoint.localLoginCode = ''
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
    chooseMedia(options) { chooser = options },
    getRandomValues({ success }) { success({randomValues: new Uint8Array(16).buffer}) },
    getImageInfo({ success }) { success({ width: 100, height: 100, type: 'jpeg' }) }
  }

  try {
    require(entryPath)
    native.takePhoto()
    assert.equal(chooser, undefined)
    await native.onLoad()
    assert.equal(native.data.status, 'failed')
    native.onShow()
    native.onShow()
    assert.equal(credentials, 1)
    native.chooseAlbum()
    assert.equal(chooser, undefined)
    await native.signIn()
    assert.equal(native.data.status, 'ready')
    native.takePhoto()
    assert.deepEqual(chooser.sourceType, ['camera'])
    await chooser.success({ tempFiles: [{ tempFilePath: 'wxfile://fixture.jpg', size: 532 }] })
    native.onShow()
    assert.equal(credentials, 2)
    assert.equal(native.data.imagePath, 'wxfile://fixture.jpg')
    native.chooseAlbum()
    assert.deepEqual(chooser.sourceType, ['album'])
    chooser.fail({ errMsg: 'chooseMedia:fail cancel' })
    assert.equal(native.data.selectionMessage, '')
    assert.equal(native.data.imagePath, 'wxfile://fixture.jpg')
    native.chooseAlbum()
    await chooser.success({ tempFiles: [{ tempFilePath: 'wxfile://large.jpg', size: 9 * 1024 * 1024 }] })
    assert.match(native.data.selectionMessage, /8 MiB/)
    assert.equal(native.data.imagePath, 'wxfile://fixture.jpg')
    native.takePhoto()
    chooser.fail({ errMsg: 'chooseMedia:fail auth denied' })
    assert.equal(native.data.showSettings, true)
    const markup = fs.readFileSync(path.join(path.dirname(entryPath), 'index.wxml'), 'utf8')
    assert.match(markup, /wx:if="{{status === 'ready'}}"[\s\S]*bindtap="takePhoto"[\s\S]*bindtap="chooseAlbum"/)
  } finally {
    endpoint.apiBase = oldBase
    endpoint.localLoginCode = oldCode
    delete require.cache[entryPath]
    delete global.Page
    delete global.wx
  }
})

test('游客预览自动建立后端会话，上传请求使用同一令牌', async () => {
  const entryPath = require.resolve(`../${output}/pages/entry/index.js`)
  const endpoint = require(`../${output}/services/environment.js`)
  const old = {...endpoint}
  endpoint.apiBase = 'http://127.0.0.1:18080/api/v1'
  endpoint.localLoginCode = 'local-approved'
  const page = {}
  const urls = []
  let choose
  global.Page = config => Object.assign(page, config, {
    data: {...config.data},
    setData(data) { Object.assign(this.data, data) }
  })
  global.wx = {
    login() { assert.fail('回环预览不应请求游客 wx.login') },
    request({url, data, header, success}) {
      urls.push(url)
      if (url.endsWith('/sessions')) {
        assert.deepEqual(data, {code: 'local-approved'})
        success({statusCode: 200, data: {code: 'OK', requestId: 'fixture',
          data: {token: 'issued-by-server', expiresAt: '2099-01-01T00:00:00Z'}}})
        return
      }
      assert.match(url, /\/events\/UPLOAD_START$/)
      assert.equal(header.Authorization, 'Bearer issued-by-server')
      success({statusCode: 200, data: {code: 'OK', data: {recorded: true}}})
    },
    chooseMedia(options) { choose = options },
    getRandomValues({success}) { success({randomValues: new ArrayBuffer(16)}) },
    getImageInfo({success}) { success({width: 5, height: 5, type: 'png'}) },
    uploadFile({url, name, header, success}) {
      assert.match(url, /\/image$/)
      assert.equal(name, 'file')
      assert.equal(header.Authorization, 'Bearer issued-by-server')
      success({statusCode: 200, data: JSON.stringify({code: 'OK', data: {
        flowId: 'fixture-flow', version: 0, expiresAt: '2099-01-01T00:00:00Z'
      }})})
    },
    navigateTo({url, success}) {
      assert.equal(url, '/pages/confirm/index')
      success()
    }
  }
  try {
    require(entryPath)
    await page.onLoad()
    assert.equal(page.data.status, 'ready')
    page.onShow()
    await page.onLoad()
    assert.equal(urls.length, 1)
    page.chooseAlbum()
    await choose.success({tempFiles: [{tempFilePath: 'wxfile://fixture.png', size: 8}]})
    await page.submit()
    assert.equal(urls.length, 2)
  } finally {
    Object.assign(endpoint, old)
    delete require.cache[entryPath]
    delete global.Page
    delete global.wx
  }
})

test('真机测试构建跳过微信登录并直接进入拍照页', async () => {
  const entryPath = require.resolve(`../${output}/pages/entry/index.js`)
  const endpoint = require(`../${output}/services/environment.js`)
  const old = {...endpoint}
  endpoint.apiBase = 'http://192.168.1.2:18081/api/v1'
  endpoint.localLoginCode = 'local-phone-preview'
  const page = {}
  global.Page = config => Object.assign(page, config, {
    data: {...config.data},
    setData(data) { Object.assign(this.data, data) }
  })
  global.wx = {
    login() { assert.fail('真机测试构建不应请求 wx.login') },
    request({url, data, success}) {
      assert.equal(url, 'http://192.168.1.2:18081/api/v1/sessions')
      assert.deepEqual(data, {code: 'local-phone-preview'})
      success({statusCode: 200, data: {code: 'OK', requestId: 'fixture',
        data: {token: 'phone-token', expiresAt: '2099-01-01T00:00:00Z'}}})
    }
  }
  try {
    require(entryPath)
    const loading = page.onLoad()
    assert.equal(page.data.status, 'ready')
    assert.equal(page.data.title, '今天吃啥')
    await loading
    assert.equal(page.data.retryLabel, '重试')
    assert.equal(page.data.status, 'ready')
    assert.equal(page.data.title, '今天吃啥')
    assert.notEqual(page.data.title, '登录失败')
    assert.equal(page.data.sessionRetry, false)
  } finally {
    Object.assign(endpoint, old)
    delete require.cache[entryPath]
    delete global.Page
    delete global.wx
  }
})

test('真机预览在会话不可达时仍显示拍照页，上传处提示局域网错误', async () => {
  const entryPath = require.resolve(`../${output}/pages/entry/index.js`)
  const endpoint = require(`../${output}/services/environment.js`)
  const old = {...endpoint}
  endpoint.apiBase = 'http://192.168.1.2:18081/api/v1'
  endpoint.localLoginCode = 'local-phone-preview'
  const page = {}
  let chooser
  global.Page = config => Object.assign(page, config, {
    data: {...config.data},
    setData(data) { Object.assign(this.data, data) }
  })
  global.wx = {
    login() { assert.fail('真机测试构建不应请求 wx.login') },
    request({fail}) { fail({errMsg: 'request:fail'}) },
    chooseMedia(options) { chooser = options },
    getRandomValues({success}) { success({randomValues: new ArrayBuffer(16)}) },
    getImageInfo({success}) { success({width: 5, height: 5, type: 'png'}) }
  }
  try {
    require(entryPath)
    const loading = page.onLoad()
    assert.equal(page.data.status, 'ready')
    assert.equal(page.data.title, '今天吃啥')
    await loading
    assert.equal(page.data.status, 'ready')
    assert.equal(page.data.title, '今天吃啥')
    assert.notEqual(page.data.retryLabel, '重试微信登录')
    assert.match(page.data.selectionMessage, /局域网测试会话/)
    assert.equal(page.data.sessionRetry, true)
    page.takePhoto()
    assert.deepEqual(chooser.sourceType, ['camera'])
    await chooser.success({tempFiles: [{tempFilePath: 'wxfile://fixture.png', size: 8}]})
    assert.equal(page.data.imagePath, 'wxfile://fixture.png')
    await page.submit()
    assert.equal(page.data.status, 'ready')
    assert.equal(page.data.title, '今天吃啥')
    assert.match(page.data.selectionMessage, /局域网测试会话/)
    assert.doesNotMatch(JSON.stringify(page.data), /重试微信登录|登录失败/)
  } finally {
    Object.assign(endpoint, old)
    delete require.cache[entryPath]
    delete global.Page
    delete global.wx
  }
})

test('本地测试凭据仅可发送到回环 API', async () => {
  const endpoint = require(`../${output}/services/environment.js`)
  const {wechatLogin} = require(`../${output}/services/wechat-login.js`)
  const old = {...endpoint}
  endpoint.apiBase = 'https://fixture.invalid/api/v1'
  endpoint.localLoginCode = 'local-approved'
  try {
    await assert.rejects(wechatLogin.wechatCode(), {code: 'SERVICE_UNAVAILABLE'})
  } finally {
    Object.assign(endpoint, old)
  }
})
