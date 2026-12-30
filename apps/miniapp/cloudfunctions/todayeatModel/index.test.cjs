const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const test = require('node:test')
const vm = require('node:vm')
const taskHelpers = require('./task')

const { APP_ID, hmac, sha256Hex, ticketCanonical, itemsDigest } = taskHelpers
const source = fs.readFileSync(path.join(__dirname, 'index.js'), 'utf8')
const secret = 'unit-test-secret-with-at-least-32-characters'

function harness(generateText, kind = 'RECOGNIZE', overrides = {}) {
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
    exports, Buffer, setTimeout, clearTimeout,
    process: { env: { TODAYEAT_MODEL_TASK_SECRET: secret } },
    console: { warn() {} }
  })
  const image = Buffer.from([0xff, 0xd8, 0xff, 0xd9])
  const items = ['鸡蛋']
  const task = {
    taskId: 'model-test-' + kind, operationId: 'operation-test', attemptId: 'attempt-test',
    kind, model: taskHelpers.modelFor(kind) || 'hy4-flash', appId: APP_ID,
    inputDigest: kind === 'RECOGNIZE' ? sha256Hex(image) : itemsDigest(items),
    expiresAt: Date.now() + 28_000,
    ...overrides
  }
  task.signature = hmac(secret, ticketCanonical(task))
  const event = kind === 'RECOGNIZE' ? { task, imageBase64: image.toString('base64') } : { task, items }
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

test('uses deepseek-v4.1-flash for generate, retry and replace tasks', async () => {
  for (const kind of ['GENERATE', 'RETRY', 'REPLACE']) {
    const run = harness(async request => {
      assert.equal(request.model, 'deepseek-v4.1-flash')
      assert.equal(request.thinking, undefined)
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

test('signs an SDK read timeout as TIMEOUT and never calls the model again', async () => {
  let attempts = 0
  const run = harness(async () => {
    attempts++
    throw Object.assign(new Error('request timeout'), { code: 'ESOCKETTIMEDOUT' })
  })
  const reply = await run.run()
  assert.equal(reply.result.failure, 'TIMEOUT')
  assert.equal(reply.result.output, null)
  assert.equal(attempts, 1)
})
