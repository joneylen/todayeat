const assert = require('node:assert/strict')
const { test } = require('node:test')
const task = require('./task')

const secret = 'unit-test-model-task-secret-value'

function ticket(overrides = {}) {
  const value = {
    taskId: '11111111-1111-4111-8111-111111111111',
    operationId: '22222222-2222-4222-8222-222222222222',
    attemptId: '33333333-3333-4333-8333-333333333333',
    kind: 'RECOGNIZE',
    model: 'hy4-flash',
    inputDigest: 'abc',
    expiresAt: Date.now() + 20000,
    appId: task.APP_ID,
    ...overrides
  }
  value.signature = task.hmac(secret, task.ticketCanonical(value))
  return value
}

test('accepts a signed ticket and rejects tampering, expiry and other models', () => {
  const signed = ticket()
  assert.equal(task.verifyTicket(secret, signed, Date.now()), '')
  assert.equal(task.verifyTicket(secret, { ...signed, inputDigest: 'changed' }, Date.now()), 'BAD_SIGNATURE')
  assert.equal(task.verifyTicket(secret, ticket({ expiresAt: Date.now() - 1 }), Date.now()), 'TIMEOUT')
  assert.equal(task.verifyTicket(secret, ticket({ model: 'deepseek-v4.1-flash' }), Date.now()), 'INVALID_TASK')
})

test('signs a result that changes when the output changes', () => {
  const signed = ticket()
  const first = task.signResult(secret, signed, { items: ['鸡蛋'] }, '')
  const second = task.signResult(secret, signed, { items: ['番茄'] }, '')
  assert.notEqual(first.signature, second.signature)
  assert.equal(first.model, 'hy4-flash')
})

test('canonical output digest matches the Java key order', () => {
  assert.equal(task.canonical({ name: '蛋', items: ['鸡蛋'] }), '{"items":["鸡蛋"],"name":"蛋"}')
})

test('copies the verified recognition prompt and keeps recipe output on the business schema', () => {
  assert.match(task.recognitionPrompt(), /"items":\["食材名"\]/)
  assert.match(task.recipePrompt(['鸡蛋']), /SIMMER/)
  assert.match(task.recipePrompt(['鸡蛋']), /盐、食用油、酱油/)
})
