const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const test = require('node:test')
const vm = require('node:vm')
const taskHelpers = require('./task')

const { APP_ID, MODEL, hmac, sha256Hex, ticketCanonical } = taskHelpers
const source = fs.readFileSync(path.join(__dirname, 'index.js'), 'utf8')
const secret = 'unit-test-secret-with-at-least-32-characters'

function harness(generateText) {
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
  const task = {
    taskId: 'recognition-test', operationId: 'operation-test', attemptId: 'attempt-test',
    kind: 'RECOGNIZE', model: MODEL, appId: APP_ID,
    inputDigest: sha256Hex(image), expiresAt: Date.now() + 28_000
  }
  task.signature = hmac(secret, ticketCanonical(task))
  const event = { task, imageBase64: image.toString('base64') }
  return { run: () => exports.main(event, {}), calls, event }
}

test('uses the remaining ticket deadline for a user-scoped fast recognition request', async () => {
  const run = harness(async request => {
    assert.equal(request.model, MODEL)
    assert.equal(request.thinking.type, 'disabled')
    assert.match(request.messages[0].content[1].image_url.url, /^data:image\/jpeg;base64,/)
    return { text: '{"items":["鸡蛋"]}' }
  })
  assert.deepEqual(Array.from((await run.run()).result.output.items), ['鸡蛋'])
  const [config] = run.calls
  assert.equal(config.user.event, run.event)
  assert.ok(config.timeout > 15_000 && config.timeout <= 27_500)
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
