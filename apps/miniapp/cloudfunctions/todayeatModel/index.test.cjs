const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const test = require('node:test')
const vm = require('node:vm')
const taskHelpers = require('./task')

const { APP_ID, hmac, sha256Hex, ticketCanonical, itemsDigest, canonical } = taskHelpers
const source = fs.readFileSync(path.join(__dirname, 'index.js'), 'utf8')
const secret = 'unit-test-secret-with-at-least-32-characters'

function harness(generateText, kind = 'RECOGNIZE', overrides = {}, context = null) {
  const calls = []
  const cloud = {
    init() {},
    getWXContext: () => ({ APPID: APP_ID, OPENID: 'unit-test-user' }),
    database: () => ({ collection: () => ({ add: async () => {}, doc: () => ({ update: async () => {} }) }) }),
    createNewInstance(config) {
      calls.push(config)
      return { ai: () => ({ createModel: () => ({ generateText }) }) }
    }
  }
  const exports = {}
  vm.runInNewContext(source, {
    require: name => name === 'wx-server-sdk' ? cloud : require(name),
    exports, Buffer, Date, setTimeout, clearTimeout,
    process: { env: { TODAYEAT_MODEL_TASK_SECRET: secret } },
    console: { warn() {} }
  })
  const image = Buffer.from([0xff, 0xd8, 0xff, 0xd9])
  const items = ['鸡蛋']
  const task = {
    taskId: 'model-test-' + kind, operationId: 'operation-test', attemptId: 'attempt-test',
    kind, model: taskHelpers.modelFor(kind) || 'hy4-flash', appId: APP_ID,
    inputDigest: kind === 'RECOGNIZE' ? sha256Hex(image)
      : context ? sha256Hex(Buffer.from(canonical(context), 'utf8')) : itemsDigest(items),
    expiresAt: Date.now() + 28_000,
    ...overrides
  }
  task.signature = hmac(secret, ticketCanonical(task))
  const event = kind === 'RECOGNIZE' ? { task, imageBase64: image.toString('base64') }
    : context ? { task, context } : { task, items }
  return { run: () => exports.main(event, {}), calls, event }
}

test('uses the remaining ticket deadline for a user-scoped fast recognition request', async () => {
  const run = harness(async request => {
    assert.equal(request.model, 'hy4-flash')
    assert.equal(request.thinking.type, 'disabled')
    assert.match(request.messages[0].content[1].image_url.url, /^data:image\/jpeg;base64,/)
    return { text: '{"items":["鸡蛋"]}' }
  })
  const reply = await run.run()
  assert.equal(reply.result.model, 'hy4-flash')
  assert.deepEqual(Array.from(reply.result.output.items), ['鸡蛋'])
  const [config] = run.calls
  assert.equal(config.user.event, run.event)
  assert.ok(config.timeout > 15_000 && config.timeout <= 27_500)
})

test('uses deepseek-v4.1-flash without thinking for generate, retry and replace tasks', async () => {
  for (const kind of ['GENERATE', 'RETRY', 'REPLACE']) {
    const run = harness(async request => {
      assert.equal(request.model, 'deepseek-v4.1-flash')
      assert.equal(request.thinking.type, 'disabled')
      assert.match(request.messages[0].content, /最终清单：鸡蛋/)
      return { text: '{"name":"煎蛋","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2 个"}],"steps":[{"method":"FRY","ingredientKeys":["egg"]}]}' }
    }, kind)
    const reply = await run.run()
    assert.equal(reply.ok, true)
    assert.equal(reply.result.kind, kind)
    assert.equal(reply.result.model, 'deepseek-v4.1-flash')
    assert.equal(reply.result.failure, '')
    assert.equal(reply.result.output.name, '煎蛋')
    assert.equal(run.calls.length, 1)
  }
})

test('returns a signed recipe after 35 seconds with time reserved for delivery', async t => {
  t.mock.timers.enable({apis: ['Date', 'setTimeout'], now: 1_000_000})
  let start
  const modelStarted = new Promise(resolve => { start = resolve })
  const run = harness(async () => {
    start()
    await new Promise(resolve => setTimeout(resolve, 35_000))
    return {text: '{"dishes":[{"name":"蒸蛋"},{"name":"炒蛋"},{"name":"鸡蛋汤"}]}'}
  }, 'GENERATE', {expiresAt: Date.now() + 53_500})
  const response = run.run()
  await modelStarted
  assert.equal(run.calls[0].timeout, 50_500)
  t.mock.timers.tick(35_000)
  const reply = await response
  assert.equal(reply.result.failure, '')
  assert.equal(reply.result.output.dishes.length, 3)
  assert.equal(reply.result.signature, hmac(secret, taskHelpers.resultCanonical(reply.result)))
})

test('rejects a recipe ticket signed with the recognition model before calling the model', async () => {
  let calls = 0
  const run = harness(async () => {
    calls++
    return { text: '{"name":"煎蛋"}' }
  }, 'GENERATE', { model: 'hy4-flash' })
  const reply = await run.run()
  assert.equal(reply.ok, false)
  assert.equal(reply.code, 'INVALID_TASK')
  assert.equal(calls, 0)
  assert.equal(run.calls.length, 0)
})

test('rejects a recognition ticket signed with the recipe model before calling the model', async () => {
  let calls = 0
  const run = harness(async () => {
    calls++
    return { text: '{"items":["鸡蛋"]}' }
  }, 'RECOGNIZE', { model: 'deepseek-v4.1-flash' })
  const reply = await run.run()
  assert.equal(reply.ok, false)
  assert.equal(reply.code, 'INVALID_TASK')
  assert.equal(calls, 0)
})

test('sends a multi-dish menu prompt when a verified context digest is supplied', async () => {
  const context = { items: ['娃娃菜', '米饭', '鸡蛋', '橘子'], diners: 2, minDishes: 3, maxDishes: 4, mode: 'MENU' }
  const run = harness(async request => {
    assert.equal(request.model, 'deepseek-v4.1-flash')
    assert.match(request.messages[0].content, /3 到 4 道菜/)
    assert.match(request.messages[0].content, /橘子/)
    return { text: '{"dishes":[{"name":"炒蛋"},{"name":"蒸蛋"},{"name":"蛋汤"}]}' }
  }, 'GENERATE', {}, context)
  const reply = await run.run()
  assert.equal(reply.ok, true)
  assert.equal(reply.result.model, 'deepseek-v4.1-flash')
  assert.equal(reply.result.output.dishes.length, 3)
  assert.equal(reply.result.failure, '')
})

test('rejects a tampered menu context before calling the model', async () => {
  const context = { items: ['鸡蛋'], diners: 1, minDishes: 2, maxDishes: 3, mode: 'MENU' }
  let calls = 0
  const run = harness(async () => {
    calls++
    return { text: '{"dishes":[]}' }
  }, 'GENERATE', {}, context)
  run.event.context.diners = 2
  const reply = await run.run()
  assert.equal(reply.ok, true)
  assert.equal(reply.result.failure, 'VALIDATION')
  assert.equal(reply.result.output, null)
  assert.equal(calls, 0)
})

test('signs an SDK read timeout as TIMEOUT and never calls the model again', async () => {
  for (const kind of ['RECOGNIZE', 'GENERATE']) {
    let attempts = 0
    const run = harness(async () => {
      attempts++
      throw Object.assign(new Error('request timeout'), { code: 'ESOCKETTIMEDOUT' })
    }, kind)
    const reply = await run.run()
    assert.equal(reply.result.failure, 'TIMEOUT')
    assert.equal(reply.result.output, null)
    assert.equal(reply.result.signature, hmac(secret, taskHelpers.resultCanonical(reply.result)))
    assert.equal(attempts, 1)
  }
})
