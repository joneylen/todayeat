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
  assert.match(task.recipePrompt(['鸡蛋']), /碗、勺/)
  assert.match(task.recipePrompt(['鸡蛋']), /适量、少许/)
})

test('multi-dish prompts carry diner range, compatible mains and bring-your-own guidance', () => {
  const menu = task.recipePrompt({items: ['娃娃菜', '米饭', '鸡蛋', '橘子'], diners: 2, minDishes: 3, maxDishes: 4, mode: 'MENU'})
  assert.match(menu, /3 到 4 道菜/)
  assert.match(menu, /"dishes"/)
  assert.match(menu, /1~3 种主料/)
  assert.match(menu, /"bring":true/)
  assert.match(menu, /最终清单：娃娃菜、米饭、鸡蛋、橘子/)
  const replace = task.recipePrompt({items: ['鸡蛋'], diners: 2, minDishes: 3, maxDishes: 4, mode: 'REPLACE',
    replaceDish: {dishId: 'd2', name: '清炒冬瓜'}, otherDishNames: ['番茄炒蛋', '蒸蛋']})
  assert.match(replace, /只能输出 1 道菜/)
  assert.match(replace, /当前要替换的菜：清炒冬瓜/)
  assert.match(replace, /番茄炒蛋、蒸蛋/)
  assert.match(replace, /"dishes"/)
  const refresh = task.recipePrompt({items: ['鸡蛋'], diners: 1, minDishes: 2, maxDishes: 3, mode: 'MENU_REFRESH',
    previousDishNames: ['炒蛋', '蒸蛋']})
  assert.match(refresh, /2 到 3 道菜/)
  assert.match(refresh, /换一批不同搭配/)
  assert.match(refresh, /炒蛋、蒸蛋/)
})

test('all recipe modes request ordered actions with concrete cooking details', () => {
  const items = ['鸡蛋']
  for (const input of [items, ...['MENU', 'MENU_REFRESH', 'REPLACE'].map(mode => ({ items, mode }))]) {
    const prompt = task.recipePrompt(input)
    assert.match(prompt, /实际操作顺序写 3–5 步/)
    assert.match(prompt, /"action":"BEAT","ingredientKeys":\["egg"\]/)
    assert.match(prompt, /"heat":"MEDIUM","seconds":45,"until":"SET"/)
    assert.match(prompt, /所有配料都要在步骤中至少引用一次/)
  }
})

test('common dish candidates require the classic mains and exclude the current table on replacement', () => {
  const menu = task.recipePrompt({items: ['西红柿', '鸡蛋', '尖椒'], mode: 'MENU'})
  assert.match(menu, /符合清单的优先候选：番茄炒蛋（番茄、鸡蛋）、番茄蛋花汤（番茄、鸡蛋）、虎皮尖椒/)
  assert.match(menu, /候选不足才用自由搭配补足道数/)
  assert.doesNotMatch(task.recipePrompt({items: ['西红柿', '尖椒'], mode: 'MENU'}), /番茄炒蛋（番茄、鸡蛋）/)
  const reselect = task.recipePrompt({items: ['西红柿', '鸡蛋', '尖椒'], mode: 'REPLACE',
    replaceDish: {name: '番茄蛋花汤'}, otherDishNames: ['番茄炒蛋']})
  assert.match(reselect, /符合清单的优先候选：虎皮尖椒/)
  const mixed = {dishes: ['西红柿炒尖椒', '虎皮尖椒', '番茄炒蛋', '青椒炒米饭'].map(name => ({name}))}
  assert.deepEqual(task.prioritizeCommonDishes(mixed, ['西红柿', '鸡蛋', '尖椒']).dishes.map(dish => dish.name),
    ['虎皮尖椒', '番茄炒蛋', '西红柿炒尖椒', '青椒炒米饭'])
})
