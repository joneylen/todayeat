const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { test } = require('node:test')
const output = process.env.TODAYEAT_MINIAPP_OUTPUT ?? 'target/test'
const contract = require('../' + output + '/eval/contract')
const cases = require('../' + output + '/eval/cases')
const evalApi = require('../' + output + '/services/cloudbase-eval')

test('eval fixtures stay labeled, rerunnable and free of personal-photo claims', () => {
  assert.equal(cases.PHOTO_CASES.length, 10)
  assert.equal(cases.INGREDIENT_CASES.length, 5)
  const labels = JSON.parse(fs.readFileSync(path.join(__dirname, '../eval-fixtures/labels.json'), 'utf8'))
  assert.match(labels.samplePolicy, /不含个人照片/)
  for (const photo of cases.PHOTO_CASES) {
    const file = path.join(__dirname, '../eval-fixtures', photo.file.replace('/eval-fixtures/', ''))
    assert.ok(fs.existsSync(file), file)
    assert.ok(photo.labels.length >= 1)
  }
  assert.deepEqual(cases.INGREDIENT_CASES[1].items, ['番茄', '鸡蛋'])
})

test('recognition and recipe contracts score misses, extras and first qualified output', () => {
  assert.deepEqual(contract.parseRecognition('```json\n{"items":["鸡蛋","番茄"]}\n```'), ['鸡蛋', '番茄'])
  const score = contract.scoreRecognition(['青椒', '红椒', '黄椒'], ['青椒', '洋葱'])
  assert.deepEqual(score.missed, ['红椒', '黄椒'])
  assert.deepEqual(score.extra, ['洋葱'])
  const recipe = contract.parseRecipe(JSON.stringify({
    name: '番茄炒蛋',
    ingredients: [
      { key: 'egg', name: '鸡蛋', role: 'MAIN', amount: '2 个', bring: false },
      { key: 'tomato', name: '番茄', role: 'MAIN', amount: '1 个', bring: false },
      { key: 'salt', name: '盐', role: 'SEASONING', amount: '适量', bring: true }
    ],
    steps: [{ text: '翻炒至熟。', ingredientKeys: ['egg', 'tomato', 'salt'] }]
  }), ['番茄', '鸡蛋'])
  assert.equal(recipe.name, '番茄炒蛋')
  assert.throws(() => contract.parseRecipe('{"name":"x"}', ['鸡蛋']))
  const usage = contract.readModelText({
    choices: [{ message: { content: '{"items":[]}' } }],
    usage: { prompt_tokens: 3, completion_tokens: 4, total_tokens: 7 }
  })
  assert.equal(usage.usage.total_tokens, 7)
})

test('eval gate stays closed by default and refuses tourist identity', () => {
  const environment = require('../' + output + '/services/environment.js')
  const oldEnabled = environment.evalEnabled
  const oldEnv = environment.cloudbaseEnvId
  environment.evalEnabled = false
  environment.cloudbaseEnvId = ''
  global.wx = {
    getAccountInfoSync: () => ({ miniProgram: { appId: 'touristappid', envVersion: 'develop' } }),
    getAppBaseInfo: () => ({ SDKVersion: '3.16.3' })
  }
  try {
    const closed = evalApi.readGate()
    assert.equal(closed.allowed, false)
    assert.match(closed.reason, /默认关闭/)
    environment.evalEnabled = true
    const missing = evalApi.readGate()
    assert.equal(missing.allowed, false)
    assert.match(missing.reason, /cloudbase-eval.local.json/)
    environment.cloudbaseEnvId = 'demo-env-1'
    const tourist = evalApi.readGate()
    assert.equal(tourist.allowed, false)
    assert.match(tourist.reason, /真实小程序身份/)
    global.wx.getAccountInfoSync = () => ({ miniProgram: { appId: 'wx1234567890abcdef', envVersion: 'release' } })
    const release = evalApi.readGate()
    assert.equal(release.allowed, false)
    assert.match(release.reason, /开发版和体验版/)
  } finally {
    environment.evalEnabled = oldEnabled
    environment.cloudbaseEnvId = oldEnv
    delete global.wx
  }
})

test('generateOnce uses official generateText shape, 30s timeout and ignores late results', async t => {
  const environment = require('../' + output + '/services/environment.js')
  const oldEnabled = environment.evalEnabled
  const oldEnv = environment.cloudbaseEnvId
  environment.evalEnabled = true
  environment.cloudbaseEnvId = 'demo-env-1'
  let initEnv
  let seen
  const pending = []
  global.wx = {
    getAccountInfoSync: () => ({ miniProgram: { appId: 'wx1234567890abcdef', envVersion: 'trial' } }),
    getAppBaseInfo: () => ({ SDKVersion: '3.16.3' }),
    getPerformance: () => ({ now: () => Date.now() }),
    cloud: {
      init({ env }) { initEnv = env },
      extend: {
        AI: {
          createModel(name) {
            assert.equal(name, 'cloudbase')
            return {
              generateText(input) {
                seen = input
                return new Promise(resolve => pending.push(resolve))
              }
            }
          }
        }
      }
    }
  }
  t.after(() => {
    environment.evalEnabled = oldEnabled
    environment.cloudbaseEnvId = oldEnv
    delete global.wx
  })

  const fast = evalApi.generateOnce('hy4-flash', 'ping', 1000)
  pending.shift()({
    choices: [{ message: { content: '{"items":["鸡蛋"]}' } }],
    usage: { prompt_tokens: 1, completion_tokens: 2, total_tokens: 3 }
  })
  const first = await fast
  assert.equal(initEnv, 'demo-env-1')
  assert.deepEqual(seen, { model: 'hy4-flash', messages: [{ role: 'user', content: 'ping' }] })
  assert.equal(first.timedOut, false)
  assert.equal(first.usage.total_tokens, 3)

  const slow = evalApi.generateOnce('deepseek-v4.1-flash', evalApi.recipePrompt(['鸡蛋']), 20)
  const timed = await slow
  assert.equal(timed.timedOut, true)
  assert.equal(timed.lateIgnored, true)
  pending.shift()({ choices: [{ message: { content: '{"name":"迟到"}' } }] })
  await new Promise(resolve => setTimeout(resolve, 30))
  assert.equal(timed.text, undefined)
})

test('recipe prompts keep identical ingredient input for both models', () => {
  const items = ['胡萝卜', '洋葱', '土豆']
  const prompt = evalApi.recipePrompt(items)
  assert.match(prompt, /胡萝卜、洋葱、土豆/)
  assert.equal(evalApi.HY4_FLASH, 'hy4-flash')
  assert.equal(evalApi.DEEPSEEK_FLASH, 'deepseek-v4.1-flash')
  assert.equal(evalApi.EVAL_TIMEOUT_MS, 30000)
})

test('ordinary test build stays closed even when a local eval config exists', () => {
  const environment = require('../' + output + '/services/environment.js')
  assert.equal(environment.evalEnabled, false)
  assert.equal(environment.cloudbaseEnvId, '')
  assert.equal(environment.cloudbaseBusinessEnabled, false)
  assert.equal(environment.cloudbaseFunctionName, '')
})

test('ordinary test build still starts on the business entry page', () => {
  const registry = JSON.parse(fs.readFileSync(path.join(__dirname, '..', output, 'app.json'), 'utf8'))
  assert.equal(registry.pages[0], 'pages/entry/index')
  const app = fs.readFileSync(path.join(__dirname, '..', output, 'app.js'), 'utf8')
  assert.doesNotMatch(app, /wx\.login|SessionState|signIn/)
})

test('eval page cold start does not log in or call a model', () => {
  const page = fs.readFileSync(path.join(__dirname, '..', output, 'pages/eval/index.js'), 'utf8')
  const service = fs.readFileSync(path.join(__dirname, '..', output, 'services/cloudbase-eval.js'), 'utf8')
  assert.doesNotMatch(page, /wx\.login|SessionState|signIn|apiBase|localLoginCode/)
  assert.match(page, /onShow\(\)/)
  assert.match(page, /onLoad\(\)/)
  const startup = page.slice(page.indexOf('refreshGate()'), page.indexOf('pickPhoto'))
  assert.match(startup, /readGate/)
  assert.doesNotMatch(startup, /generateOnce|generateText|initCloud/)
  assert.match(service, /cloud\.init\(\{ env: environment_1\.cloudbaseEnvId \}\)/)
})

test('eval sources do not hardcode AppID or call business quota APIs', () => {
  const files = [
    'services/cloudbase-eval.js',
    'pages/eval/index.js',
    'eval/contract.js',
    'eval/cases.js'
  ]
  for (const file of files) {
    const text = fs.readFileSync(path.join(__dirname, '..', output, file), 'utf8')
    assert.doesNotMatch(text, /wx[a-f0-9]{16}/i)
    assert.doesNotMatch(text, /ModelClient|PERSONAL_LIMIT|todayeat-dev/)
    assert.doesNotMatch(text, /data:image\/[a-z]+;base64,[A-Za-z0-9+/=]{20,}/)
  }
})
