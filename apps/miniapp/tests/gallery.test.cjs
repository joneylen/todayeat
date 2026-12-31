const test = require('node:test')
const assert = require('node:assert/strict')
const {GalleryBinding} = require('../' + (process.env.TODAYEAT_MINIAPP_OUTPUT || 'target/test') + '/services/gallery')

const tick = () => new Promise(resolve => setImmediate(resolve))

test('only the latest recipe name can update the image; repeated refreshes reuse the lookup', async () => {
  const pending = new Map()
  const shown = []
  const binding = new GalleryBinding((token, kind, names) => new Promise(resolve => {
    assert.equal(token, 'session')
    assert.equal(kind, 'RECIPE')
    assert.equal(names.length, 1)
    assert.ok(!pending.has(names[0]))
    pending.set(names[0], resolve)
  }))
  const update = name => binding.sync('RECIPE', [name], async () => 'session', images => shown.push(images))
  update('酸辣土豆丝')
  update('酸辣土豆丝')
  await tick()
  update('番茄炒蛋')
  await tick()
  assert.deepEqual(shown, [{}, {}])
  pending.get('番茄炒蛋')({'番茄炒蛋': 'https://fixture.invalid/tomato-egg'})
  pending.get('酸辣土豆丝')({'酸辣土豆丝': 'https://fixture.invalid/potato'})
  await tick()
  assert.deepEqual(shown, [{}, {}, {'番茄炒蛋': 'https://fixture.invalid/tomato-egg'}])
})

test('missing ingredient and failed image request leave placeholders; hide discards pending result', async () => {
  const shown = []
  let resolve
  const binding = new GalleryBinding((token, kind, names) => new Promise(done => {
    assert.equal(kind, 'INGREDIENT')
    assert.deepEqual(names, ['番茄', '未收录食材'])
    resolve = done
  }))
  binding.sync('INGREDIENT', ['番茄', '未收录食材'], async () => 'session', images => shown.push(images))
  await tick()
  binding.reset()
  resolve({'番茄': 'https://fixture.invalid/tomato'})
  await tick()
  assert.deepEqual(shown, [{}])
  const unavailable = new GalleryBinding(async () => { throw new Error('network') })
  unavailable.sync('INGREDIENT', ['未收录食材'], async () => 'session', images => shown.push(images))
  await tick()
  assert.deepEqual(shown, [{}, {}])
})

test('recipe gallery displays the fallback immediately, publishes a background receipt and reuses the hit', async t => {
  const build = '../' + (process.env.TODAYEAT_MINIAPP_OUTPUT || 'target/test')
  const api = require(build + '/services/flow-api')
  const cloud = require(build + '/services/cloudbase-business')
  const original = [api.request, cloud.acquireGalleryPhoto, cloud.galleryFileUrls]
  t.after(() => { [api.request, cloud.acquireGalleryPhoto, cloud.galleryFileUrls] = original })
  const name = '凉拌黄瓜'
  const fileId = 'cloud://fixture.bucket/photo.jpg'
  const photo = 'https://fixture.invalid/cucumber'
  const receipt = {fileId, requestId: 'commons:123', elapsedMs: 7, signature: 'fixture'}
  const task = {key: 'fixture', kind: 'RECIPE', name}
  let finish
  let saved = false
  let starts = 0
  cloud.acquireGalleryPhoto = requested => {
    assert.equal(requested, task)
    starts++
    return new Promise(resolve => { finish = resolve })
  }
  cloud.galleryFileUrls = async () => new Map([[fileId, photo]])
  api.request = async (token, method, url, payload) => {
    assert.equal(url, '/gallery/lookup')
    if (payload.receipts) {
      assert.deepEqual(payload.receipts, [{name, receipt}])
      saved = true
    } else {
      assert.equal(payload.resultId, 'delivered-result')
    }
    return saved ? {items: [{name, fileId}]} : {items: [], tasks: [task]}
  }
  const first = new GalleryBinding()
  const shown = []
  const render = binding => binding.sync('RECIPE', [name], async () => 'session', images => shown.push(images), 'delivered-result')
  render(first)
  assert.deepEqual(shown, [{}])
  await tick()
  assert.equal(starts, 1)
  assert.deepEqual(shown, [{}])
  finish(receipt)
  await tick()
  assert.deepEqual(shown.at(-1), {[name]: photo})
  render(new GalleryBinding())
  await tick()
  assert.equal(starts, 1)
  assert.deepEqual(shown.at(-1), {[name]: photo})
})

test('recognized ingredients share a single background lookup across aliases and publish for both display names', async t => {
  const build = '../' + (process.env.TODAYEAT_MINIAPP_OUTPUT || 'target/test')
  const api = require(build + '/services/flow-api')
  const cloud = require(build + '/services/cloudbase-business')
  const original = [api.request, cloud.acquireGalleryPhoto, cloud.galleryFileUrls]
  t.after(() => { [api.request, cloud.acquireGalleryPhoto, cloud.galleryFileUrls] = original })
  const name = '卷心菜'
  const alias = '包菜'
  const fileId = 'cloud://fixture.bucket/ingredient.jpg'
  const photo = 'https://fixture.invalid/cabbage'
  const task = {key: 'ingredient-fixture', kind: 'INGREDIENT', name}
  const receipt = {fileId}
  let starts = 0
  let finish
  let published = false
  cloud.acquireGalleryPhoto = () => { starts++; return new Promise(resolve => { finish = resolve }) }
  cloud.galleryFileUrls = async () => new Map([[fileId, photo]])
  api.request = async (_token, _method, _url, body) => {
    assert.equal(body.kind, 'INGREDIENT')
    if (body.receipts) {
      assert.deepEqual(body.names, [name])
      assert.deepEqual(body.receipts, [{name, receipt}])
      published = true
    } else {
      assert.equal(body.recognitionId, 'real-recognition')
    }
    return published ? {items: body.names.map(name => ({name, fileId}))}
      : {items: [], tasks: [task, {...task, lookupName: alias}]}
  }
  const shown = []
  const render = () => new GalleryBinding().sync('INGREDIENT', [alias, name], async () => 'fixture',
    images => shown.push(images), 'real-recognition')
  render()
  assert.deepEqual(shown, [{}])
  await tick()
  assert.equal(starts, 1)
  finish(receipt)
  await tick()
  assert.deepEqual(shown.at(-1), {[name]: photo, [alias]: photo})
  render()
  await tick()
  assert.equal(starts, 1)
  assert.deepEqual(shown.at(-1), {[name]: photo, [alias]: photo})
})
