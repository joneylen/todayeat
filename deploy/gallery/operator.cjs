const fs = require('node:fs')
const {randomUUID} = require('node:crypto')
const [command, id, argument] = process.argv.slice(2)
const environment = process.env
const base = environment.TODAYEAT_GALLERY_API || 'http://todayeat-server:8080/api/v1'
const operatorKey = environment.TODAYEAT_GALLERY_OPERATOR_KEY
const session = environment.TODAYEAT_GALLERY_SESSION
const UUID = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i

async function request(method, route, data) {
  const response = await fetch(base + '/gallery' + route, {
    method, headers: {'Content-Type': 'application/json', Authorization: 'Bearer ' + session,
      'X-Gallery-Operator-Key': operatorKey},
    body: data === undefined ? undefined : JSON.stringify(data),
    signal: AbortSignal.timeout(12000)
  })
  const body = await response.json()
  if (!response.ok || body.code !== 'OK') throw new Error('API ' + response.status + ' ' + (body.code || 'UNKNOWN'))
  return body.data
}

async function invoke(miniProgram, ticket, recoverOnly) {
  const call = randomUUID()
  await miniProgram.evaluate((task, readOnly, id) => {
    const calls = globalThis.todayeatGalleryCalls || (globalThis.todayeatGalleryCalls = {})
    calls[id] = null
    wx.cloud.init({env: 'todayeat-dev-d8goa4p68ec12693a'})
    wx.cloud.callFunction({name: 'todayeatGallery', data: {ticket: task, recoverOnly: readOnly}})
      .then(reply => { calls[id] = reply.result || {ok: false, code: 'EMPTY_REPLY'} })
      .catch(error => { calls[id] = {ok: false, code: String(error?.errCode || 'CALL_FAILED')} })
    return true
  }, ticket, recoverOnly, call)
  const end = Date.now() + 190000
  while (Date.now() < end) {
    const result = await miniProgram.evaluate(id => {
      const calls = globalThis.todayeatGalleryCalls
      const reply = calls?.[id]
      if (reply) delete calls[id]
      return reply || null
    }, call)
    if (result) return result
    await new Promise(resolve => setTimeout(resolve, 1250))
  }
  return {ok: false, code: 'PREVIEW_WAIT_TIMEOUT'}
}

async function main() {
  if (!operatorKey || !session) throw new Error('OPERATOR_AUTH_UNCONFIGURED')
  if (['approve', 'reject'].includes(command) && /^[0-9a-f]{64}$/.test(id)) {
    console.log(JSON.stringify(await request('POST', '/jobs/' + id + '/' + command)))
    return
  }
  if (!UUID.test(id)) throw new Error('EXPECTED_BATCH_UUID')
  const batch = '/batches/' + id
  if (command === 'submit') {
    console.log(JSON.stringify(await request('PUT', batch, JSON.parse(fs.readFileSync(argument, 'utf8')))))
    return
  }
  const {items} = await request('GET', batch)
  if (command === 'status') {
    console.log(JSON.stringify(items))
    return
  }
  const limit = Number(argument)
  if (!['run', 'recover'].includes(command) || !Number.isInteger(limit) || limit < 1 || limit > 60
      || !environment.TODAYEAT_GALLERY_PREVIEW_WS) throw new Error('EXPECTED_ACTION_LIMIT_AND_PREVIEW_WS')
  const automator = require('miniprogram-automator')
  const miniProgram = await automator.connect({wsEndpoint: environment.TODAYEAT_GALLERY_PREVIEW_WS})
  try {
    for (const job of items.filter(item => ['QUEUED', 'DISPATCHED'].includes(item.state)).slice(0, limit)) {
      const started = Date.now()
      const path = '/jobs/' + job.key
      const ticket = await request('POST', path + '/ticket')
      const recovering = command === 'recover' || job.state === 'DISPATCHED'
      let result = await invoke(miniProgram, ticket, recovering)
      const priorOutcomeUnknown = recovering && result?.code === 'OUTCOME_UNKNOWN'
      if (command === 'run' && recovering && result?.code === 'NOT_STARTED') {
        result = await invoke(miniProgram, ticket, false)
      }
      if (!result?.ok) {
        console.log(JSON.stringify({key: job.key, name: job.name, code: result?.code, stage: result?.stage,
          detail: result?.detail, elapsedMs: Date.now() - started}))
        if (priorOutcomeUnknown) continue
        if (command === 'run') throw new Error('STOPPED_FOR_RECONCILIATION')
        continue
      }
      const stored = await request('POST', path + '/receipt', result.receipt)
      console.log(JSON.stringify({...stored, totalElapsedMs: Date.now() - started}))
    }
  } finally {
    miniProgram.disconnect()
  }
}

main().catch(error => {
  console.error(error.message)
  process.exitCode = 1
})
