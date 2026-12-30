const assert = require('node:assert/strict')
const { test } = require('node:test')
const task = require('./task')

const secret = 'unit-test-model-task-secret-value'

function ticket(overrides = {}) {
  const kind = overrides.kind || 'RECOGNIZE'
  const value = {
    taskId: '11111111-1111-4111-8111-111111111111',
    operationId: '22222222-2222-4222-8222-222222222222',
    attemptId: '33333333-3333-4333-8333-333333333333',
    kind,
    model: task.modelFor(kind),
    inputDigest: 'abc',
    expiresAt: Date.now() + 20000,
    appId: task.APP_ID,
    ...overrides
  }
  value.signature = task.hmac(secret, task.ticketCanonical(value))
  return value
}

test('maps task kinds to their required models', () => {
  assert.equal(task.modelFor('RECOGNIZE'), 'hy4-flash')
  assert.equal(task.modelFor('GENERATE'), 'deepseek-v4.1-flash')
  assert.equal(task.modelFor('RETRY'), 'deepseek-v4.1-flash')
  assert.equal(task.modelFor('REPLACE'), 'deepseek-v4.1-flash')
  assert.equal(task.modelFor('OTHER'), null)
  assert.deepEqual(task.MODELS, {
    RECOGNIZE: 'hy4-flash',
    GENERATE: 'deepseek-v4.1-flash',
    RETRY: 'deepseek-v4.1-flash',
    REPLACE: 'deepseek-v4.1-flash'
  })
})

test('accepts signed tickets only when model matches kind', () => {
  const signed = ticket()
  assert.equal(task.verifyTicket(secret, signed, Date.now()), '')
  assert.equal(task.verifyTicket(secret, { ...signed, inputDigest: 'changed' }, Date.now()), 'BAD_SIGNATURE')
  assert.equal(task.verifyTicket(secret, ticket({ expiresAt: Date.now() - 1 }), Date.now()), 'TIMEOUT')
  for (const kind of ['GENERATE', 'RETRY', 'REPLACE']) {
    const generated = ticket({ kind })
    assert.equal(generated.model, 'deepseek-v4.1-flash')
    assert.equal(task.verifyTicket(secret, generated, Date.now()), '')
    assert.equal(task.verifyTicket(secret, ticket({ kind, model: 'hy4-flash' }), Date.now()), 'INVALID_TASK')
  }
  assert.equal(task.verifyTicket(secret, ticket({ kind: 'RECOGNIZE', model: 'deepseek-v4.1-flash' }), Date.now()),
    'INVALID_TASK')
  assert.equal(task.verifyTicket(secret, ticket({ kind: 'UNKNOWN' }), Date.now()), 'INVALID_TASK')
})

test('signs a result with the verified kind model and changes when output changes', () => {
  const recognition = ticket()
  const first = task.signResult(secret, recognition, { items: ['鸡蛋'] }, '')
  const second = task.signResult(secret, recognition, { items: ['番茄'] }, '')
  assert.notEqual(first.signature, second.signature)
  assert.equal(first.model, 'hy4-flash')
  const generated = ticket({ kind: 'GENERATE' })
  const recipe = task.signResult(secret, generated, { name: '煎蛋' }, '')
  assert.equal(recipe.model, 'deepseek-v4.1-flash')
  assert.equal(recipe.kind, 'GENERATE')
  assert.notEqual(recipe.signature, task.signResult(secret, generated, { name: '炒蛋' }, '').signature)
})

test('canonical output digest matches the Java key order', () => {
  assert.equal(task.canonical({ name: '蛋', items: ['鸡蛋'] }), '{"items":["鸡蛋"],"name":"蛋"}')
})

test('copies the verified recognition prompt and keeps recipe output on the business schema', () => {
  assert.match(task.recognitionPrompt(), /"items":\["食材名"\]/)
  assert.match(task.recipePrompt(['鸡蛋']), /SIMMER/)
  assert.match(task.recipePrompt(['鸡蛋']), /盐、食用油、酱油/)
})
