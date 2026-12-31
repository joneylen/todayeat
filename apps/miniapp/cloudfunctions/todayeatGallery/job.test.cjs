const test = require('node:test')
const assert = require('node:assert/strict')
const {createHash, createHmac} = require('node:crypto')
const {run} = require('./job')
const {findCommons} = require('./commons')

function fixture(kind = 'RECIPE', name = '酸辣土豆丝') {
  const now = 1798600000000
  const secret = 'development-fixture-key-not-for-cloud'
  const key = createHash('sha256').update([kind, name].join('\n')).digest('hex')
  const expires = now / 1000 + 90
  const signature = createHmac('sha256', secret).update(['ticket', key, kind, name, expires].join('\n')).digest('hex')
  const ticket = {key, kind, name, expires, signature}
  const config = {secret, prefix: 'cloud://fixture.bucket/', freeUntil: now + 60000, freeEvidence: 'fixture',
    reference: 'data:image/jpeg;base64,fixture'}
  const store = new Map()
  let calls = 0
  const deps = {
    now: () => now,
    exists: async path => store.has(path),
    read: async path => store.get(path),
    insert: async (path, value) => {
      if (store.has(path)) return false
      store.set(path, value)
      return true
    },
    generate: async input => {
      calls++
      assert.equal(input.model, 'hy-image-v3.5-preview')
      assert.equal(input.footnote, 'AI示意图')
      assert.equal(input.size, '1024x1024')
      assert.ok(input.messages[0].content[0].text.includes(name))
      if (kind === 'INGREDIENT') {
        assert.equal(input.messages[0].content[1].image_url.url, config.reference)
      } else {
        assert.equal(input.messages[0].content.length, 1)
      }
      return {id: 'mock-trace', choices: [{delta: {image: {url: 'https://fixture.invalid/model-output'}}}]}
    },
    download: async () => Buffer.from('89504e470d0a1a0a', 'hex'),
    upload: async (path, bytes) => {
      store.set(path, bytes)
      return config.prefix + path
    }
  }
  return {ticket, config, deps, store, calls: () => calls}
}

function automaticFixture(kind, name) {
  const f = fixture(kind, name)
  const ticket = f.ticket
  ticket.signature = createHmac('sha256', f.config.secret)
    .update(['auto-ticket', ticket.key, ticket.kind, ticket.name, ticket.expires].join('\n')).digest('hex')
  f.config.automatic = true
  f.deps.findWeb = async () => undefined
  return f
}

test('requires both an authenticated ticket and current free-quota evidence', async () => {
  const f = fixture()
  assert.equal((await run({...f.ticket, name: '水煮蛋'}, f.config, f.deps)).code, 'INVALID_TICKET')
  assert.equal((await run(f.ticket, {...f.config, freeUntil: f.deps.now()}, f.deps)).code, 'FREE_QUOTA_UNVERIFIED')
  assert.equal((await run(f.ticket, {...f.config, recoverOnly: true}, f.deps)).code, 'NOT_STARTED')
  assert.equal(f.calls(), 0)
  assert.equal(f.store.size, 0)
})

test('concurrent duplicate and later recovery reuse the durable image and receipt', async () => {
  const f = fixture()
  const results = await Promise.all([run(f.ticket, f.config, f.deps), run(f.ticket, f.config, f.deps)])
  const completed = results.find(result => result.ok)
  assert.ok(completed)
  assert.equal(f.calls(), 1)
  const recovered = await run(f.ticket, {...f.config, freeUntil: 0, recoverOnly: true}, f.deps)
  assert.deepEqual(recovered, completed)
  assert.equal(f.calls(), 1)
  assert.match(completed.receipt.fileId, /^cloud:\/\/fixture\.bucket\/todayeat-gallery\/[a-f0-9]{64}\.png$/)
  assert.equal(JSON.stringify([...f.store]).includes('model-output'), false)
})

test('interrupted transfer stays uncertain and does not trigger another model call', async () => {
  const f = fixture()
  await assert.rejects(run(f.ticket, f.config, {...f.deps, upload: async () => { throw new Error('network') }}))
  assert.equal((await run(f.ticket, f.config, f.deps)).code, 'OUTCOME_UNKNOWN')
  assert.equal(f.calls(), 1)
})

test('ingredient is square and requires the same style reference before claiming a model call', async () => {
  const f = fixture('INGREDIENT', '小葱')
  assert.equal((await run(f.ticket, {...f.config, reference: ''}, f.deps)).code, 'REFERENCE_UNCONFIGURED')
  assert.equal(f.calls(), 0)
  assert.equal((await run(f.ticket, f.config, f.deps)).ok, true)
  assert.equal(f.calls(), 1)
})

test('verified retries use an independent once-only marker and keep the first image', async () => {
  const f = fixture()
  const initial = await run(f.ticket, f.config, f.deps)
  const retryConfig = {...f.config, retryKeys: [f.ticket.key]}
  const retry = await run(f.ticket, retryConfig, f.deps)
  assert.match(retry.receipt.fileId, /-r1\.png$/)
  assert.notEqual(retry.receipt.fileId, initial.receipt.fileId)
  assert.deepEqual(await run(f.ticket, retryConfig, f.deps), retry)
  assert.equal(f.calls(), 2)
})

test('automatic gallery acquires one online photo for concurrent and recovered requests', async () => {
  const f = automaticFixture()
  f.config.autoModelEnabled = false
  let webCalls = 0
  f.deps.findWeb = async () => {
    webCalls++
    return {requestId: 'commons:123', bytes: await f.deps.download()}
  }
  const completion = (await Promise.all([run(f.ticket, f.config, f.deps), run(f.ticket, f.config, f.deps)]))
    .find(reply => reply.ok)
  assert.equal(webCalls, 1)
  assert.equal(f.calls(), 0)
  assert.match(completion.receipt.fileId, /-auto\.png$/)
  assert.equal(completion.receipt.requestId, 'commons:123')
  assert.deepEqual(await run(f.ticket, f.config, f.deps), completion)
  assert.equal(webCalls, 1)
  assert.equal((await run(f.ticket, {...f.config, automatic: false}, f.deps)).code, 'INVALID_TICKET')
})

test('automatic gallery generates only after the web lookup misses and does not replay an interrupted upload', async () => {
  const f = automaticFixture()
  let searched = false
  f.deps.findWeb = async () => { searched = true }
  const generate = f.deps.generate
  f.deps.generate = async input => { assert.equal(searched, true); return generate(input) }
  const failedUpload = {...f.deps, upload: async () => { throw new Error('upload failed') }}
  await assert.rejects(run(f.ticket, f.config, failedUpload), /upload failed/)
  assert.equal((await run(f.ticket, f.config, f.deps)).code, 'OUTCOME_UNKNOWN')
  assert.equal(f.calls(), 1)
})

test('Commons limits automatic picks to a matching CC0 photo on the official file host', async () => {
  const pages = [
    {pageid: 1, title: 'File:番茄炒蛋烩面.jpg', imageinfo: [{mime: 'image/jpeg',
      url: 'https://upload.wikimedia.org/noodles.jpg', extmetadata: {LicenseUrl: {value: 'https://creativecommons.org/publicdomain/zero/1.0/'}}}]},
    {pageid: 2, title: 'File:Tomato with egg.jpg', imageinfo: [{mime: 'image/jpeg',
      url: 'https://upload.wikimedia.org/restricted.jpg', extmetadata: {LicenseUrl: {value: 'https://creativecommons.org/licenses/by-nc/4.0/'}}}]},
    {pageid: 3, title: 'File:Tomato with egg.jpg', imageinfo: [{mime: 'image/jpeg',
      size: 2000000, url: 'https://upload.wikimedia.org/egg.jpg', thumburl: 'https://thumb.wikimedia.org/egg.jpg',
      extmetadata: {LicenseUrl: {value: 'http://creativecommons.org/publicdomain/zero/1.0/deed.en'}}}]}
  ]
  const result = await findCommons('番茄炒蛋', {
    query: async address => {
      const query = new URL(address)
      assert.equal(query.hostname, 'commons.wikimedia.org')
      assert.equal(query.searchParams.get('pageids'), '183835239')
      return {query: {pages}}
    },
    download: async (address, hosts) => {
      assert.equal(address, 'https://thumb.wikimedia.org/egg.jpg')
      assert.deepEqual(hosts, ['upload.wikimedia.org', 'thumb.wikimedia.org'])
      return Buffer.from('ffd8ffffd9', 'hex')
    },
    format: bytes => bytes.length ? 'jpg' : undefined
  })
  assert.equal(result.requestId, 'commons:3')
})

test('automatic ingredients check the web first and retain the single-ingredient model fallback', async () => {
  const web = automaticFixture('INGREDIENT', '柠檬')
  web.config.reference = undefined
  web.deps.findWeb = async (name, kind) => {
    assert.equal(name, '柠檬')
    assert.equal(kind, 'INGREDIENT')
    return {requestId: 'commons:72', bytes: await web.deps.download()}
  }
  const [first, second] = await Promise.all([run(web.ticket, web.config, web.deps), run(web.ticket, web.config, web.deps)])
  assert.equal((first.ok ? first : second).receipt.requestId, 'commons:72')
  assert.equal(web.calls(), 0)
  const fallback = automaticFixture('INGREDIENT', '红枣')
  const response = await run(fallback.ticket, fallback.config, fallback.deps)
  assert.equal(response.ok, true)
  assert.equal(fallback.calls(), 1)
})

test('Commons ingredient lookup prefers matching produce and excludes a dish with the same category', async () => {
  const license = {value: 'http://creativecommons.org/publicdomain/zero/1.0/deed.en'}
  const pages = [
    {pageid: 5, title: 'File:Fried cabbage.jpg', imageinfo: [{mime: 'image/jpeg',
      thumburl: 'https://thumb.wikimedia.org/fried-cabbage.jpg', extmetadata: {LicenseUrl: license, Categories: {value: 'Cabbage'}}}]},
    {pageid: 6, title: 'File:Green cabbage.jpg', imageinfo: [{mime: 'image/jpeg',
      thumburl: 'https://thumb.wikimedia.org/green-cabbage.jpg', extmetadata: {LicenseUrl: license}}]}
  ]
  const result = await findCommons('包菜', {
    kind: 'INGREDIENT',
    query: async address => {
      assert.equal(new URL(address).searchParams.get('titles'), 'File:Green cabbage.jpg')
      return {query: {pages}}
    },
    download: async url => {
      assert.equal(url, 'https://thumb.wikimedia.org/green-cabbage.jpg')
      return Buffer.from('ffd8ffffd9', 'hex')
    },
    format: () => 'jpg'
  })
  assert.equal(result.requestId, 'commons:6')
})
