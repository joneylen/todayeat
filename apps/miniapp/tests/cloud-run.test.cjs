const assert = require('node:assert/strict')
const crypto = require('node:crypto')
const fs = require('node:fs')
const path = require('node:path')
const { execFileSync } = require('node:child_process')
const { test } = require('node:test')
const miniapp = path.resolve(__dirname, '..')
const output = process.env.TODAYEAT_MINIAPP_OUTPUT ?? 'target/test'
const script = path.join(miniapp, 'scripts/package-native.cjs')
const cloudEnv = 'todayeat-d7ggt4eagb2b40415'
const cloudService = 'todayeat-server'
const cloudBase = 'https://todayeat-server-377033-11-1586954990.sh.run.tcloudbase.com/api/v1'

function sha256(file) {
  return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex')
}

function buildCloud(target = 'target/cloud') {
  execFileSync(process.execPath, [script, '--cloud'], {
    cwd: miniapp, env: { ...process.env, TODAYEAT_MINIAPP_OUTPUT: target }, stdio: 'pipe'
  })
}

function cloudEnvironment() {
  const { cloudRunEnabled, cloudRunEnvId, cloudRunService, cloudRunApiBase } = require(`../${output}/services/environment.js`)
  return { cloudRunEnabled, cloudRunEnvId, cloudRunService, cloudRunApiBase }
}

function withCloudEnvironment(wx, run) {
  const endpoint = require(`../${output}/services/environment.js`)
  const old = { ...endpoint }
  Object.assign(endpoint, {
    apiBase: '',
    localLoginCode: '',
    cloudbaseEnvId: 'todayeat-dev-d8goa4p68ec12693a',
    cloudbaseBusinessEnabled: true,
    cloudbaseFunctionName: 'todayeatModel',
    cloudRunEnabled: true,
    cloudRunEnvId: cloudEnv,
    cloudRunService: cloudService,
    cloudRunApiBase: cloudBase
  })
  const hadWx = 'wx' in global
  const oldWx = global.wx
  global.wx = wx
  return Promise.resolve().then(run).finally(() => {
    Object.assign(endpoint, old)
    if (hadWx) global.wx = oldWx
    else delete global.wx
  })
}

test('云托管独立构建写入运行时标志、AppID 与业务云开发环境，且与其他模式互斥', () => {
  buildCloud()
  const dir = path.join(miniapp, 'target/cloud')
  const env = fs.readFileSync(path.join(dir, 'services/environment.js'), 'utf8')
  assert.match(env, /exports\.apiBase = ""/)
  assert.match(env, /exports\.localLoginCode = ""/)
  assert.match(env, /exports\.evalEnabled = false/)
  assert.match(env, /exports\.cloudbaseEnvId = "todayeat-dev-d8goa4p68ec12693a"/)
  assert.match(env, /exports\.cloudbaseBusinessEnabled = true/)
  assert.match(env, /exports\.cloudbaseFunctionName = "todayeatModel"/)
  assert.match(env, /exports\.cloudRunEnabled = true/)
  assert.match(env, new RegExp(`exports\\.cloudRunEnvId = "${cloudEnv}"`))
  assert.match(env, new RegExp(`exports\\.cloudRunService = "${cloudService}"`))
  assert.match(env, new RegExp(`exports\\.cloudRunApiBase = "${cloudBase}"`))
  assert.doesNotMatch(env, /127\.0\.0\.1|192\.168\.|appSecret|secret|AppSecret/i)

  const config = JSON.parse(fs.readFileSync(path.join(dir, 'project.config.json'), 'utf8'))
  assert.equal(config.appid, 'wx3d07daa33a436854')
  assert.equal(config.cloudfunctionRoot, 'cloudfunctions/')
  assert.equal(config.setting.urlCheck, false)
  assert.ok(fs.existsSync(path.join(dir, 'cloudfunctions/todayeatModel/index.js')))
  assert.ok(fs.existsSync(path.join(dir, 'cloudfunctions/todayeatGallery/index.js')))
  const privateConfig = JSON.parse(fs.readFileSync(path.join(dir, 'project.private.config.json'), 'utf8'))
  assert.equal(privateConfig.libVersion, '3.16.3')
  assert.doesNotMatch(JSON.stringify(config) + JSON.stringify(privateConfig), /secret|appSecret|AppSecret/i)

  for (const flag of ['--local-preview', '--phone-preview', '--eval', '--test']) {
    assert.throws(() => execFileSync(process.execPath, [script, '--cloud', flag], {
      cwd: miniapp, stdio: 'pipe'
    }), /requires its own build configuration/)
  }
  assert.throws(() => execFileSync(process.execPath, [script, '--cloud'], {
    cwd: miniapp, env: { ...process.env, TODAYEAT_MINIAPP_LOCAL_SESSION: 'approved' }, stdio: 'pipe'
  }), /requires its own build configuration/)
})

test('本地、预览与评估模式的 environment.js 产物保持原样', (t) => {
  assert.equal(cloudEnvironment().cloudRunEnabled, undefined)
  const expectedDefault =
    'exports.apiBase = ""\nexports.localLoginCode = ""\nexports.evalEnabled = false\n' +
    'exports.cloudbaseEnvId = ""\nexports.cloudbaseBusinessEnabled = false\nexports.cloudbaseFunctionName = ""\n'
  assert.equal(fs.readFileSync(path.join(miniapp, 'target/test/services/environment.js'), 'utf8'), expectedDefault)

  const target = path.join(miniapp, 'target')
  fs.mkdirSync(target, { recursive: true })
  const fixtureRoot = fs.mkdtempSync(path.join(target, 'cloud-regression-'))
  t.after(() => fs.rmSync(fixtureRoot, { recursive: true, force: true }))
  for (const input of ['scripts/package-native.cjs', 'tsconfig.json', 'src', 'cloudfunctions']) {
    fs.cpSync(path.join(miniapp, input), path.join(fixtureRoot, input), {
      recursive: true,
      filter: source => path.basename(source) !== 'node_modules'
    })
  }
  const fixtureConfig = path.join(fixtureRoot, 'config')
  fs.mkdirSync(fixtureConfig)
  fs.writeFileSync(path.join(fixtureConfig, 'cloudbase-eval.local.json'), JSON.stringify({
    enabled: true,
    cloudbaseEnvId: 'todayeat-dev-d8goa4p68ec12693a'
  }))

  const businessTail =
    'exports.cloudbaseEnvId = "todayeat-dev-d8goa4p68ec12693a"\n' +
    'exports.cloudbaseBusinessEnabled = true\nexports.cloudbaseFunctionName = "todayeatModel"\n'
  const modes = [
    { flag: '--local-preview', output: 'target/cloud-regression-local',
      env: { TODAYEAT_MINIAPP_API_BASE: 'http://127.0.0.1:18080/api/v1' },
      expected: 'exports.apiBase = "http://127.0.0.1:18080/api/v1"\n' +
        'exports.localLoginCode = "local-approved"\nexports.evalEnabled = false\n' + businessTail },
    { flag: '--phone-preview', output: 'target/cloud-regression-phone',
      env: { TODAYEAT_MINIAPP_API_BASE: 'http://192.168.1.2:18081/api/v1' },
      expected: 'exports.apiBase = "http://192.168.1.2:18081/api/v1"\n' +
        'exports.localLoginCode = "local-phone-preview"\nexports.evalEnabled = false\n' + businessTail,
      hash: 'a5f91a94ea152c0da53423e7bb6f38658f0c468d228b38ef570fa3742150fbda' },
    { flag: '--eval', output: 'target/cloud-regression-eval',
      expected: 'exports.apiBase = ""\nexports.localLoginCode = ""\nexports.evalEnabled = true\n' +
        'exports.cloudbaseEnvId = "todayeat-dev-d8goa4p68ec12693a"\n' +
        'exports.cloudbaseBusinessEnabled = false\nexports.cloudbaseFunctionName = ""\n' }
  ]
  for (const mode of modes) {
    execFileSync(process.execPath, [path.join(fixtureRoot, 'scripts/package-native.cjs'), mode.flag], {
      cwd: fixtureRoot,
      env: { ...process.env, TODAYEAT_MINIAPP_OUTPUT: mode.output, ...(mode.env || {}) },
      stdio: 'pipe'
    })
    const file = path.join(fixtureRoot, mode.output, 'services/environment.js')
    assert.equal(fs.readFileSync(file, 'utf8'), mode.expected, mode.flag)
    if (mode.hash) assert.equal(sha256(file), mode.hash, mode.flag)
  }
})

test('云托管 JSON 请求经 callContainer 传递 env、service、Authorization、幂等键和超时', async () => {
  const calls = []
  const wx = {
    cloud: {
      init(options) { calls.push({ init: options }) },
      callContainer(options) {
        calls.push(options)
        return Promise.resolve({ statusCode: 200, data: { code: 'OK', requestId: 'r', data: { recorded: true } } })
      }
    },
    request() { assert.fail('云托管模式不应使用 wx.request 调用后端 JSON 接口') }
  }
  await withCloudEnvironment(wx, async () => {
    const { request, FlowError } = require(`../${output}/services/flow-api.js`)
    const result = await request('issued-token', 'POST', '/flows/00000000-0000-4000-8000-000000000001/recipes',
      { items: ['鸡蛋'] }, 'idempotency-1', 55000)
    assert.deepEqual(result, { recorded: true })
    assert.deepEqual(calls[0], { init: { env: 'todayeat-dev-d8goa4p68ec12693a' } })
    const sent = calls[1]
    assert.deepEqual(sent.config, { env: cloudEnv })
    assert.equal(sent.path, '/api/v1/flows/00000000-0000-4000-8000-000000000001/recipes')
    assert.equal(sent.method, 'POST')
    assert.deepEqual(sent.data, { items: ['鸡蛋'] })
    assert.equal(sent.timeout, 15000)
    assert.equal(sent.header.Authorization, 'Bearer issued-token')
    assert.equal(sent.header['Idempotency-Key'], 'idempotency-1')
    assert.equal(sent.header['content-type'], 'application/json')
    assert.equal(sent.header['X-WX-SERVICE'], cloudService)

    calls.length = 0
    const gallery = await request('issued-token', 'POST', '/gallery/lookup', { kind: 'INGREDIENT', names: ['鸡蛋'] },
      undefined, 6000)
    assert.deepEqual(gallery, { recorded: true })
    assert.equal(calls[0].path, '/api/v1/gallery/lookup')
    assert.equal(calls[0].timeout, 6000)
    assert.equal(calls[0].header['X-WX-SERVICE'], cloudService)
    assert.equal('Idempotency-Key' in calls[0].header, false)

    await assert.rejects(async () => {
      wx.cloud.callContainer = () => Promise.reject({ errMsg: 'callContainer:fail request timeout' })
      await request('t', 'GET', '/flows/x/lookups/y')
    }, error => error instanceof FlowError && error.code === 'TIMEOUT')
    await assert.rejects(async () => {
      wx.cloud.callContainer = () => Promise.reject({ errMsg: 'errCode: 102002 请求超时' })
      await request('t', 'GET', '/flows/x/lookups/y')
    }, error => error instanceof FlowError && error.code === 'TIMEOUT')
    await assert.rejects(async () => {
      wx.cloud.callContainer = () => Promise.reject({ errMsg: 'callContainer:fail network' })
      await request('t', 'GET', '/flows/x/lookups/y')
    }, error => error instanceof FlowError && error.code === 'NETWORK')
    wx.cloud.callContainer = () => Promise.resolve({
      statusCode: 403, data: { code: 'INTERNAL_ACCESS_DENIED', requestId: 'r' }
    })
    await assert.rejects(request('t', 'GET', '/flows/x/lookups/y'),
      error => error instanceof FlowError && error.code === 'INTERNAL_ACCESS_DENIED')
  })
})

test('云托管上传先经 wx.cloud.uploadFile 传对象存储，再以 fileId 提交后端', async () => {
  const calls = []
  let failUpload = false
  const fileId = 'cloud://todayeat-d7ggt4eagb2b40415.746f-todayeat-d7ggt4eagb2b40415-1586954990/todayeat-uploads/photo.png'
  const wx = {
    cloud: {
      init() {},
      callContainer(options) {
        calls.push({ kind: 'container', options })
        if (options.path.endsWith('/image')) {
          return Promise.resolve({ statusCode: 200, data: { code: 'OK', data: {
            flowId: '00000000-0000-4000-8000-000000000001', version: 0, expiresAt: '2099-01-01T00:00:00Z'
          } } })
        }
        return Promise.resolve({ statusCode: 200, data: { code: 'OK', data: { recorded: true } } })
      },
      uploadFile(options) {
        calls.push({ kind: 'upload', options })
        if (failUpload) return Promise.reject({ errMsg: 'uploadFile:fail' })
        return Promise.resolve({ fileID: fileId })
      }
    },
    uploadFile() { assert.fail('云托管模式不应通过公网域名 wx.uploadFile 上传原图') }
  }
  await withCloudEnvironment(wx, async () => {
    const { upload, FlowError } = require(`../${output}/services/flow-api.js`)
    let started = 0
    const result = await upload('issued-token', '00000000-0000-4000-8000-000000000001',
      'wxfile://photo.png', '00000000-0000-4000-8000-000000000000', () => { started++ })
    assert.equal(started, 1)
    assert.equal(result.version, 0)
    assert.equal(calls.length, 3)
    assert.equal(calls[0].kind, 'container')
    assert.equal(calls[0].options.path, '/api/v1/flows/00000000-0000-4000-8000-000000000001/events/UPLOAD_START')
    assert.equal(calls[0].options.header['X-WX-SERVICE'], cloudService)
    assert.equal(calls[0].options.header.Authorization, 'Bearer issued-token')
    assert.deepEqual(calls[0].options.data, { previousFlowId: '00000000-0000-4000-8000-000000000000' })
    assert.equal(calls[1].kind, 'upload')
    assert.match(calls[1].options.cloudPath, /^todayeat-uploads\/00000000-0000-4000-8000-000000000001-\d+\.png$/)
    assert.equal(calls[1].options.filePath, 'wxfile://photo.png')
    assert.deepEqual(calls[1].options.config, { env: cloudEnv })
    assert.equal(calls[2].kind, 'container')
    assert.equal(calls[2].options.path, '/api/v1/flows/00000000-0000-4000-8000-000000000001/image')
    assert.equal(calls[2].options.method, 'POST')
    assert.deepEqual(calls[2].options.data, { fileId })
    assert.equal(calls[2].options.header.Authorization, 'Bearer issued-token')
    assert.equal(calls[2].options.header['X-WX-SERVICE'], cloudService)
    assert.equal(calls[2].options.timeout, 15000)
    failUpload = true
    await assert.rejects(upload('issued-token', '00000000-0000-4000-8000-000000000001', 'wxfile://photo.png'),
      error => error instanceof FlowError && error.code === 'UPLOAD_FAILED')
  })
})

test('云托管登录通过 callContainer 换取后端会话并使用 wx.login 临时码', async () => {
  const calls = []
  const wx = {
    login({ success }) { success({ code: 'one-time-wechat-code' }) },
    cloud: {
      init() {},
      callContainer(options) {
        calls.push(options)
        return Promise.resolve({ statusCode: 200, data: { code: 'OK', requestId: 'r',
          data: { token: 'cloud-session-token', expiresAt: '2099-01-01T00:00:00Z' } } })
      }
    },
    request() { assert.fail('云托管登录不应使用 wx.request') }
  }
  await withCloudEnvironment(wx, async () => {
    const { wechatLogin } = require(`../${output}/services/wechat-login.js`)
    const { login, LoginError } = require(`../${output}/services/session-api.js`)
    const session = await login(wechatLogin)
    assert.deepEqual(session, { token: 'cloud-session-token', expiresAt: '2099-01-01T00:00:00Z' })
    assert.equal(calls.length, 1)
    assert.equal(calls[0].config.env, cloudEnv)
    assert.equal(calls[0].path, '/api/v1/sessions')
    assert.equal(calls[0].method, 'POST')
    assert.deepEqual(calls[0].data, { code: 'one-time-wechat-code' })
    assert.equal(calls[0].timeout, 8000)
    assert.equal(calls[0].header['X-WX-SERVICE'], cloudService)
    assert.equal(calls[0].header['content-type'], 'application/json')
    wx.cloud.callContainer = () => Promise.reject({ errMsg: 'callContainer:fail' })
    await assert.rejects(login(wechatLogin), error => error instanceof LoginError && error.code === 'LOGIN_UNAVAILABLE')
  })
})

test('云托管入口自动取得会话，并用同一令牌完成拍照上传主流程', async () => {
  const entryPath = require.resolve(`../${output}/pages/entry/index.js`)
  const calls = []
  const uploads = []
  const page = {}
  const fileId = 'cloud://todayeat-d7ggt4eagb2b40415.746f-todayeat-d7ggt4eagb2b40415-1586954990/todayeat-uploads/cloud.png'
  const wx = {
    login({ success }) { success({ code: 'one-time-wechat-code' }) },
    cloud: {
      init() {},
      callContainer(options) {
        calls.push(options)
        if (options.path === '/api/v1/sessions') {
          return Promise.resolve({ statusCode: 200, data: { code: 'OK', requestId: 'r',
            data: { token: 'cloud-session-token', expiresAt: '2099-01-01T00:00:00Z' } } })
        }
        if (options.path.endsWith('/image')) {
          return Promise.resolve({ statusCode: 200, data: { code: 'OK', requestId: 'r', data: {
            flowId: '00000000-0000-4000-8000-000000000000', version: 0, expiresAt: '2099-01-01T00:00:00Z'
          } } })
        }
        return Promise.resolve({ statusCode: 200, data: { code: 'OK', requestId: 'r', data: { recorded: true } } })
      },
      uploadFile(options) {
        uploads.push(options)
        return Promise.resolve({ fileID: fileId })
      }
    },
    getRandomValues({ success }) { success({ randomValues: new ArrayBuffer(16) }) },
    getImageInfo({ success }) { success({ width: 5, height: 5, type: 'png' }) },
    chooseMedia(options) { choose = options },
    uploadFile() { assert.fail('云托管模式不应通过公网域名 wx.uploadFile 上传原图') },
    navigateTo({ url, success }) {
      assert.equal(url, '/pages/confirm/index')
      success()
    }
  }
  let choose
  delete require.cache[entryPath]
  global.Page = config => Object.assign(page, config, {
    data: { ...config.data },
    setData(data) { Object.assign(this.data, data) }
  })
  try {
    await withCloudEnvironment(wx, async () => {
      require(entryPath)
      await page.onLoad()
      assert.equal(page.data.status, 'ready')
      assert.equal(page.data.title, '今天吃啥')
      assert.equal(page.data.sessionRetry, false)
      assert.equal(calls.length, 1)
      assert.equal(calls[0].path, '/api/v1/sessions')
      page.chooseAlbum()
      await choose.success({ tempFiles: [{ tempFilePath: 'wxfile://cloud.png', size: 8 }] })
      await page.submit()
      assert.equal(calls.length, 3)
      assert.equal(calls[1].path, '/api/v1/flows/00000000-0000-4000-8000-000000000000/events/UPLOAD_START')
      assert.equal(calls[1].header.Authorization, 'Bearer cloud-session-token')
      assert.equal(uploads.length, 1)
      assert.equal(uploads[0].filePath, 'wxfile://cloud.png')
      assert.deepEqual(uploads[0].config, { env: cloudEnv })
      assert.equal(calls[2].path, '/api/v1/flows/00000000-0000-4000-8000-000000000000/image')
      assert.deepEqual(calls[2].data, { fileId })
      assert.equal(calls[2].header.Authorization, 'Bearer cloud-session-token')
      assert.equal(page.data.selectionMessage, '')
    })
  } finally {
    delete require.cache[entryPath]
    delete global.Page
  }
})
