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
