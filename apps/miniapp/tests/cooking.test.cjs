const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { test } = require('node:test')
const output = process.env.TODAYEAT_MINIAPP_OUTPUT ?? 'target/test'
const { Cooking } = require('../' + output + '/state/cooking')
const { upload } = require('../' + output + '/services/flow-api')

const flowId = 'flow-fixture'
const image = {flowId, version: 0, expiresAt: '2099-01-01T00:00:00Z'}
const recipe = {name: '水煮蛋', ingredients: [{key: 'egg', name: '鸡蛋', role: 'MAIN', amount: '1 个', bring: false}],
  steps: [{text: '将鸡蛋煮熟。', ingredientKeys: ['egg']}]}
const recognition = {operationId: 'recognition', items: ['鸡蛋', '青椒'], version: 0, budgetRemainingMs: 10000}
const candidate = {operationId: 'generate', resultId: 'first', baseVersion: 0, expiresAt: '2098-01-01T00:00:00Z',
  finalItems: ['鸡蛋', '番茄'], recipe, budgetRemainingMs: 10000}

function fixture(t) {
  let sequence = 0
  let tick = 0
  let wall = Date.parse('2026-12-28T00:00:00Z')
  const waiting = []
  const seen = []
  const left = []
  const expected = (method, suffix, response, body, key) => waiting.push({method, suffix, response, body, key})
  const success = data => ({statusCode: 200, data: {code: 'OK', requestId: 'fixture', data}})
  global.wx = {
    getRandomValues({success}) {
      const bytes = new Uint8Array(16)
      bytes[15] = ++sequence
      success({randomValues: bytes.buffer})
    },
    request(options) {
      const next = waiting.shift()
      assert.ok(next, 'unexpected HTTP request ' + options.url)
      assert.equal(options.method, next.method)
      assert.ok(options.url.endsWith(next.suffix), options.url)
      assert.equal(options.header.Authorization, 'Bearer fixture')
      if (next.body) assert.deepEqual(options.data, next.body)
      if (next.key) assert.equal(options.header['Idempotency-Key'], next.key)
      seen.push(options)
      if (typeof next.response === 'function') return next.response(options)
      options.success(success(next.response))
    }
  }
  t.after(() => { delete global.wx })
  const session = new Cooking(image, async () => 'fixture', value => left.push(value), () => wall, () => tick)
  return {session, expected, seen, waiting, left, advance: value => { tick += value; wall += value }, success}
}

test('build registers the native entry, confirmation and recipe pages', () => {
  const root = path.join(__dirname, '..', output)
  const registry = JSON.parse(fs.readFileSync(path.join(root, 'app.json')))
  assert.deepEqual(registry.pages, ['pages/entry/index', 'pages/confirm/index', 'pages/recipe/index', 'pages/eval/index'])
  for (const page of registry.pages) {
    for (const extension of ['json', 'js', 'wxml', 'wxss']) assert.ok(fs.existsSync(path.join(root, page + '.' + extension)))
  }
})

test('starts the flow then uploads the same original on retry', async t => {
  const f = fixture(t)
  const requestPath = '/flows/' + flowId
  for (let attempt = 0; attempt < 2; attempt++) {
    f.expected('PUT', requestPath + '/events/UPLOAD_START', {recorded: true}, {previousFlowId: 'prior'})
  }
  let tries = 0
  global.wx.uploadFile = options => {
    assert.ok(options.url.endsWith(requestPath + '/image'))
    assert.equal(options.filePath, 'wxfile://original.png')
    assert.equal(options.name, 'file')
    assert.equal(options.header.Authorization, 'Bearer fixture')
    if (++tries === 1) options.fail({errMsg: 'network'})
    else options.success({statusCode: 200, data: JSON.stringify(f.success(image).data)})
  }
  await assert.rejects(upload('fixture', flowId, 'wxfile://original.png', 'prior'), /UPLOAD_FAILED/)
  assert.deepEqual(await upload('fixture', flowId, 'wxfile://original.png', 'prior'), image)
})

test('recognizes, edits, confirms before rendering, replaces and saves manually', async t => {
  const f = fixture(t)
  const {session, expected} = f
  expected('POST', '/recognitions', recognition, {})
  await Promise.all([session.recognize(), session.recognize()])
  assert.deepEqual(session.items, ['鸡蛋', '青椒'])
  assert.equal(f.seen.length, 1)
  expected('PUT', '/events/LIST_SHOWN', {recorded: true}, {operationId: 'recognition'})
  session.shown()
  await new Promise(resolve => setImmediate(resolve))
  session.remove(1)
  session.add('  番茄 ')
  session.add('番茄')
  session.add('！')
  assert.deepEqual(session.items, ['鸡蛋', '番茄'])
  expected('POST', '/recipes', candidate, {recognitionId: 'recognition', items: ['鸡蛋', '番茄'], version: 0, diners: 2})
  expected('PUT', '/operations/generate/decision', options => {
    assert.equal(session.result, undefined)
    assert.equal(session.page, 'confirm')
    options.success(f.success({state: 'DELIVERED', version: 1, resultId: 'first'}))
  }, {action: 'ACCEPT', resultId: 'first', baseVersion: 0})
  await session.generate()
  assert.equal(session.page, 'recipe')
  assert.equal(session.saved, false)
  expected('PUT', '/events/RECIPE_SHOWN', {recorded: true}, {operationId: 'generate', resultId: 'first'})
  session.shown()
  await new Promise(resolve => setImmediate(resolve))
  expected('POST', '/replacements', {...candidate, operationId: 'replacement', resultId: 'second', baseVersion: 1},
    {resultId: 'first', version: 1})
  expected('PUT', '/operations/replacement/decision', {state: 'DELIVERED', version: 2, resultId: 'second'})
  await session.replace()
  expected('PUT', '/saved-recipes/second', {resultId: 'second', saved: true}, {})
  await Promise.all([session.save(), session.save()])
  assert.equal(session.saved, true)
  session.recover()
  assert.equal(session.page, 'confirm')
  assert.deepEqual(session.items, candidate.finalItems)
  assert.equal(f.waiting.length, 0)
})

test('a timeout requires a separate lookup and a new user action', async t => {
  const f = fixture(t)
  const {session, expected} = f
  expected('POST', '/recognitions', options => options.fail({errMsg: 'request:fail timeout'}))
  await session.recognize()
  assert.equal(session.checking, true)
  const firstKey = f.seen[0].header['Idempotency-Key']
  expected('GET', '/lookups/' + firstKey, {lookupState: 'RUNNING'})
  await session.recognize()
  assert.equal(session.checking, true)
  expected('GET', '/lookups/' + firstKey, {lookupState: 'NOT_ACCEPTED'})
  await session.recognize()
  assert.equal(session.checking, false)
  assert.equal(f.seen.filter(request => request.method === 'POST').length, 1)
  expected('POST', '/recognitions', recognition)
  await session.recognize()
  assert.notEqual(f.seen.at(-1).header['Idempotency-Key'], firstKey)
  assert.deepEqual(session.items, recognition.items)
})

test('late confirmation preserves the old recipe until lookup and does not save on the recovery click', async t => {
  const f = fixture(t)
  const {session, expected} = f
  expected('POST', '/recognitions', recognition)
  await session.recognize()
  expected('POST', '/recipes', candidate)
  expected('PUT', '/operations/generate/decision', {state: 'DELIVERED', version: 1, resultId: 'first'})
  await session.generate()
  const next = {...candidate, operationId: 'replacement', resultId: 'second', baseVersion: 1}
  expected('POST', '/replacements', next)
  expected('PUT', '/operations/replacement/decision', options => {
    f.advance(10001)
    options.success(f.success({state: 'DELIVERED', version: 2, resultId: 'second'}))
  })
  await session.replace()
  const key = f.seen.find(value => value.url.endsWith('/replacements')).header['Idempotency-Key']
  assert.equal(session.result.resultId, 'first')
  expected('GET', '/lookups/' + key, {...next, lookupState: 'DELIVERED', version: 2})
  expected('PUT', '/operations/replacement/decision', {state: 'DELIVERED', version: 2, resultId: 'second'})
  expected('POST', '/replacements', {...next, version: 2, deliveryState: 'DELIVERED'}, {resultId: 'first', version: 1}, key)
  await session.save()
  assert.equal(session.result.resultId, 'second')
  assert.equal(session.saved, false)
  expected('PUT', '/saved-recipes/second', {saved: true})
  await session.save()
  assert.equal(session.saved, true)
})

for (const size of [3, 300 * 1024, 3 * 1024 * 1024]) {
  test(`business task sends ${size} byte original and submits the signed result`, async t => {
    const f = fixture(t)
    const environment = require('../' + output + '/services/environment.js')
    const previous = {
      enabled: environment.cloudbaseBusinessEnabled,
      env: environment.cloudbaseEnvId,
      name: environment.cloudbaseFunctionName
    }
    environment.cloudbaseBusinessEnabled = true
    environment.cloudbaseEnvId = 'todayeat-dev-d8goa4p68ec12693a'
    environment.cloudbaseFunctionName = 'todayeatModel'
    t.after(() => {
      environment.cloudbaseBusinessEnabled = previous.enabled
      environment.cloudbaseEnvId = previous.env
      environment.cloudbaseFunctionName = previous.name
    })
    const task = {
      taskId: '11111111-1111-4111-8111-111111111111',
      operationId: 'recognition',
      attemptId: 'attempt',
      kind: 'RECOGNIZE',
      model: 'hy4-flash',
      inputDigest: 'abc',
      expiresAt: Date.now() + 20000,
      appId: 'wx3d07daa33a436854',
      signature: 'sig'
    }
    const signed = { taskId: task.taskId, signature: 'result-sig', output: { items: ['鸡蛋'] } }
    global.wx.cloud = {
      init() {},
      CDN(options) {
        assert.deepEqual(options, { type: 'filePath', filePath: 'wxfile://eggs.jpg' })
        return 'cdn-marker'
      },
      callFunction: async options => {
        assert.equal(options.name, 'todayeatModel')
        assert.equal(options.data.task.taskId, task.taskId)
        assert.equal(options.data.imageBase64, size === 3 ? 'ZWdn' : undefined)
        assert.equal(options.data.imageUrl, size === 3 ? undefined : 'cdn-marker')
        assert.equal(options.data.model, undefined)
        return { result: { ok: true, result: signed } }
      }
    }
    global.wx.getFileSystemManager = () => ({
      stat({ success }) { success({ stats: { size } }) },
      readFile({ success }) {
        assert.equal(size, 3)
        success({ data: 'ZWdn' })
      }
    })
    const session = new (require('../' + output + '/state/cooking').Cooking)(
      image, async () => 'fixture', () => {}, () => Date.parse('2026-12-28T00:00:00Z'), () => 0, 'wxfile://eggs.jpg')
    f.expected('POST', '/recognitions', { operationId: 'recognition', state: 'TASK', budgetRemainingMs: 10000, task }, {})
    f.expected('POST', '/operations/recognition/model-result', recognition, { taskId: task.taskId, result: signed })
    await session.recognize()
    assert.deepEqual(session.items, ['鸡蛋', '青椒'])
  })
}

function enableBusinessCloud(t) {
  const environment = require('../' + output + '/services/environment.js')
  const previous = {
    enabled: environment.cloudbaseBusinessEnabled,
    env: environment.cloudbaseEnvId,
    name: environment.cloudbaseFunctionName
  }
  environment.cloudbaseBusinessEnabled = true
  environment.cloudbaseEnvId = 'todayeat-dev-d8goa4p68ec12693a'
  environment.cloudbaseFunctionName = 'todayeatModel'
  t.after(() => {
    environment.cloudbaseBusinessEnabled = previous.enabled
    environment.cloudbaseEnvId = previous.env
    environment.cloudbaseFunctionName = previous.name
  })
}

test('menu selection saves and replaces its own dish, then refreshes the whole menu', async t => {
  const {session, expected, waiting, success} = fixture(t)
  const first = {...recipe, dishId: 'd1'}
  const second = {...recipe, dishId: 'd2', name: '蒸蛋'}
  const next = {...second, name: '煎蛋'}
  expected('POST', '/recognitions', recognition)
  await session.recognize()
  session.selectDiners(1)
  expected('POST', '/recipes', {...candidate, diners: 1, dishes: [first, second]},
    {recognitionId: 'recognition', items: recognition.items, version: 0, diners: 1})
  expected('PUT', '/operations/generate/decision', {state: 'DELIVERED', version: 1, resultId: 'first'})
  await session.generate()
  session.selectDish(1)
  assert.equal(session.selectedDish, second)
  expected('PUT', '/saved-recipes/first', {saved: true}, {dishId: 'd2'})
  await session.save()
  assert.equal(session.saved, true)
  session.selectDish(0)
  assert.equal(session.saved, false)
  expected('PUT', '/saved-recipes/first', {saved: true}, {dishId: 'd1'})
  await session.save()
  session.selectDish(1)

  expected('POST', '/replacements', options => {
    session.selectDish(0)
    assert.equal(session.selectedDish, second)
    options.success(success({...candidate, operationId: 'replace', resultId: 'second', baseVersion: 1,
      diners: 1, dishes: [first, next]}))
  }, {resultId: 'first', version: 1, dishId: 'd2'})
  expected('PUT', '/operations/replace/decision', {state: 'DELIVERED', version: 2, resultId: 'second'})
  await Promise.all([session.replace(), session.refreshMenu(), session.save()])
  assert.deepEqual(session.dishes, [first, next])
  assert.equal(session.selectedDish, next)
  assert.equal(session.saved, false)
  session.selectDish(0)
  assert.equal(session.saved, true)

  const refreshed = [{...first, name: '番茄炒蛋'}, {...second, name: '鸡蛋汤'}]
  expected('POST', '/replacements', {...candidate, operationId: 'refresh', resultId: 'third', baseVersion: 2,
    diners: 1, dishes: refreshed}, {resultId: 'second', version: 2, scope: 'MENU'})
  expected('PUT', '/operations/refresh/decision', {state: 'DELIVERED', version: 3, resultId: 'third'})
  await session.refreshMenu()
  assert.deepEqual(session.dishes, refreshed)
  assert.equal(session.selectedIndex, 0)
  assert.equal(session.saved, false)
  assert.equal(waiting.length, 0)
})

test('failed menu refresh cancels its task and stale version keeps the selected dish', async t => {
  const f = fixture(t)
  enableBusinessCloud(t)
  const dishes = [{...recipe, dishId: 'd1'}, {...recipe, dishId: 'd2', name: '蒸蛋'}]
  f.session.result = {...candidate, diners: 1, dishes, version: 0}
  f.session.page = 'recipe'
  f.session.selectDish(1)
  global.wx.cloud = {init() {}, callFunction: async () => ({result: {ok: false, code: 'UNAVAILABLE'}})}
  const task = {kind: 'REPLACE', model: 'deepseek-v4.1-flash', taskId: 'refresh', items: []}
  f.expected('POST', '/replacements', {operationId: 'refresh', state: 'TASK', budgetRemainingMs: 10000, task},
    {resultId: 'first', version: 0, scope: 'MENU'})
  f.expected('PUT', '/operations/refresh/decision', {state: 'CANCELLED'}, {action: 'CANCEL'})
  await f.session.refreshMenu()
  assert.equal(f.session.checking, false)
  assert.equal(f.session.selectedDish, dishes[1])
  f.expected('POST', '/replacements', options => options.success({statusCode: 409, data: {code: 'FLOW_CONFLICT'}}),
    {resultId: 'first', version: 0, dishId: 'd2'})
  await f.session.replace()
  assert.equal(f.session.selectedDish, dishes[1])
  assert.equal(f.session.result.resultId, 'first')
  assert.equal(f.waiting.length, 0)
})

test('business generate accepts a signed menu after 35 seconds independently of recognition', async t => {
  const f = fixture(t)
  enableBusinessCloud(t)
  const task = {
    taskId: 'generate-task', operationId: 'generate', attemptId: 'attempt',
    kind: 'GENERATE', model: 'deepseek-v4.1-flash', inputDigest: 'abc',
    expiresAt: Date.now() + 53500, appId: 'wx3d07daa33a436854', signature: 'sig',
    items: ['鸡蛋', '青椒'],
    context: {mode: 'MENU', diners: 6, minDishes: 6, maxDishes: 7, items: ['鸡蛋', '青椒']}
  }
  const signed = { taskId: task.taskId, signature: 'result-sig', output: { name: '水煮蛋' } }
  const calls = []
  global.wx.cloud = {
    init() {},
    callFunction: async options => {
      calls.push(options)
      assert.equal(options.name, 'todayeatModel')
      assert.equal(options.data.task.model, 'deepseek-v4.1-flash')
      assert.equal(options.data.task.kind, 'GENERATE')
      assert.deepEqual(options.data.context, task.context)
      f.advance(35000)
      return { result: { ok: true, result: signed } }
    }
  }
  f.expected('POST', '/recognitions', options => {
    f.advance(9529)
    options.success(f.success(recognition))
  })
  await f.session.recognize()
  f.session.selectDiners(6)
  f.session.selectDiners(7)
  f.expected('POST', '/recipes', { operationId: 'generate', state: 'TASK', budgetRemainingMs: 53500, task },
    { recognitionId: 'recognition', items: ['鸡蛋', '青椒'], version: 0, diners: 6 })
  f.expected('POST', '/operations/generate/model-result', candidate, { taskId: task.taskId, result: signed })
  f.expected('PUT', '/operations/generate/decision', { state: 'DELIVERED', version: 1, resultId: 'first' },
    { action: 'ACCEPT', resultId: 'first', baseVersion: 0 })
  await f.session.generate()
  assert.equal(calls.length, 1)
  assert.equal(f.session.page, 'recipe')
  assert.equal(f.session.result.recipe.name, '水煮蛋')
  assert.equal(f.waiting.length, 0)
})

test('discarded recipe after the new deadline cancels and requires read-only lookup', async t => {
  const f = fixture(t)
  enableBusinessCloud(t)
  const task = {taskId: 'late', kind: 'GENERATE', model: 'deepseek-v4.1-flash'}
  global.wx.cloud = {init() {}, callFunction: async () => {
    f.advance(53501)
    return {result: {ok: true, result: {taskId: 'late'}}}
  }}
  f.expected('POST', '/recognitions', recognition)
  await f.session.recognize()
  f.expected('POST', '/recipes', {operationId: 'late', state: 'TASK', budgetRemainingMs: 53500, task})
  f.expected('PUT', '/operations/late/decision', {state: 'CANCELLED'}, {action: 'CANCEL'})
  await f.session.generate()
  assert.equal(f.session.checking, true)
  assert.equal(f.session.result, undefined)
  f.expected('GET', '/lookups/' + f.seen[1].header['Idempotency-Key'], {lookupState: 'CANCELLED'})
  await f.session.generate()
  assert.equal(f.session.checking, false)
  assert.equal(f.waiting.length, 0)
})

test('mismatched task model is rejected and releases the accepted operation before the next generate', async t => {
  const f = fixture(t)
  enableBusinessCloud(t)
  let cloudCalls = 0
  global.wx.cloud = {
    init() {},
    callFunction: async () => {
      cloudCalls++
      throw new Error('cloud function must not be called for a mismatched task model')
    }
  }
  f.expected('POST', '/recognitions', recognition)
  await f.session.recognize()
  const wrong = {
    taskId: 'wrong-model', operationId: 'generate', attemptId: 'attempt',
    kind: 'GENERATE', model: 'hy4-flash', inputDigest: 'abc',
    expiresAt: Date.now() + 20000, appId: 'wx3d07daa33a436854', signature: 'sig', items: ['鸡蛋', '青椒']
  }
  f.expected('POST', '/recipes', { operationId: 'generate', state: 'TASK', budgetRemainingMs: 10000, task: wrong })
  f.expected('PUT', '/operations/generate/decision', { state: 'CANCELLED' }, { action: 'CANCEL' })
  await f.session.generate()
  assert.equal(cloudCalls, 0)
  assert.equal(f.session.page, 'confirm')
  assert.equal(f.session.message, '请检查食材名称和数量。')
  assert.equal(f.session.checking, false)
  assert.equal(f.waiting.length, 0)

  // The next click uses a fresh key and succeeds with the recipe model instead of hitting FLOW_CONFLICT.
  const valid = { ...wrong, taskId: 'valid-model', model: 'deepseek-v4.1-flash' }
  const signed = { taskId: valid.taskId, signature: 'result-sig', output: { name: '水煮蛋' } }
  global.wx.cloud.callFunction = async options => {
    cloudCalls++
    assert.equal(options.data.task.model, 'deepseek-v4.1-flash')
    return { result: { ok: true, result: signed } }
  }
  f.expected('POST', '/recipes', { operationId: 'generate', state: 'TASK', budgetRemainingMs: 10000, task: valid })
  f.expected('POST', '/operations/generate/model-result', candidate, { taskId: valid.taskId, result: signed })
  f.expected('PUT', '/operations/generate/decision', { state: 'DELIVERED', version: 1, resultId: 'first' })
  await f.session.generate()
  assert.equal(cloudCalls, 1)
  assert.equal(f.session.page, 'recipe')
  assert.equal(f.waiting.length, 0)
})
