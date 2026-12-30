const {createServer, request} = require('node:http')
const {randomUUID} = require('node:crypto')
const {BlockList, isIPv4} = require('node:net')

const backend = 'http://127.0.0.1:18080'
const uuid = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}'
const flowRoute = new RegExp(`^/api/v1/flows/(${uuid})/(.+)$`, 'i')
const recoveryRoutes = new RegExp(`^lookups/${uuid}$`, 'i')
const decisionRoutes = new RegExp(`^operations/${uuid}/decision$`, 'i')
const modelResultRoutes = new RegExp(`^operations/${uuid}/model-result$`, 'i')
const forwardedHeaders = ['authorization', 'content-type', 'content-length', 'idempotency-key']

function respond(res, status, code) {
  res.writeHead(status, {'Content-Type': 'application/json', 'Cache-Control': 'no-store'})
  res.end(JSON.stringify({code, requestId: randomUUID()}))
}

function createPhonePreview(host, prefix, upstream = backend) {
  const subnet = new BlockList()
  subnet.addSubnet(host, prefix, 'ipv4')
  const sessions = new Map()

  async function login(req, res) {
    let body = ''
    for await (const chunk of req.setEncoding('utf8')) {
      body += chunk
      if (body.length > 1024) {
        respond(res, 400, 'INVALID_INPUT')
        return
      }
    }
    let code
    try { code = JSON.parse(body)?.code } catch {}
    if (code !== 'local-phone-preview') {
      respond(res, 401, 'LOGIN_CODE_INVALID')
      return
    }
    const reply = await fetch(upstream + '/api/v1/sessions', {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({code: 'local-approved'}),
      signal: AbortSignal.timeout(8000)
    })
    const envelope = await reply.json()
    const now = Date.now()
    for (const [token, session] of sessions) {
      if (session.expiresAt <= now) sessions.delete(token)
    }
    if (reply.ok && envelope.code === 'OK') {
      const {token, expiresAt} = envelope.data
      sessions.set('Bearer ' + token, {expiresAt: Date.parse(expiresAt), flows: new Set()})
    }
    res.writeHead(reply.status, {'Content-Type': 'application/json', 'Cache-Control': 'no-store'})
    res.end(JSON.stringify(envelope))
  }

  async function handle(req, res) {
    if (!isIPv4(req.socket.remoteAddress) || !subnet.check(req.socket.remoteAddress, 'ipv4')) {
      respond(res, 403, 'INTERNAL_ACCESS_DENIED')
      return
    }
    if (req.method === 'POST' && req.url === '/api/v1/sessions') {
      await login(req, res)
      return
    }
    const save = new RegExp(`^/api/v1/saved-recipes/(${uuid})$`, 'i').exec(req.url)
    const match = flowRoute.exec(req.url)
    const flow = match?.[1]?.toLowerCase()
    const route = match?.[2]
    const start = req.method === 'PUT' && route === 'events/UPLOAD_START'
    const galleryLookup = req.method === 'POST' && req.url === '/api/v1/gallery/lookup'
    const allowed = !!save && req.method === 'PUT' || start || galleryLookup ||
      req.method === 'PUT' && (route === 'events/LIST_SHOWN' || route === 'events/RECIPE_SHOWN') ||
      req.method === 'POST' && (route === 'image' || route === 'recognitions' || route === 'recipes' || route === 'replacements') ||
      req.method === 'GET' && recoveryRoutes.test(route) ||
      req.method === 'PUT' && decisionRoutes.test(route) ||
      req.method === 'POST' && modelResultRoutes.test(route)
    if (!allowed) {
      respond(res, 404, 'RESOURCE_UNAVAILABLE')
      return
    }
    const session = sessions.get(req.headers.authorization)
    if (!session || !(session.expiresAt > Date.now())) {
      respond(res, 401, 'SESSION_EXPIRED')
      return
    }
    if (!save && !start && !galleryLookup && !session.flows.has(flow)) {
      respond(res, 404, 'RESOURCE_UNAVAILABLE')
      return
    }
    const headers = Object.fromEntries(forwardedHeaders.filter(name => req.headers[name])
      .map(name => [name, req.headers[name]]))
    const outgoing = request(upstream + req.url, {method: req.method, headers}, reply => {
      if (start && reply.statusCode === 200) session.flows.add(flow)
      res.writeHead(reply.statusCode, {
        'Content-Type': reply.headers['content-type'] || 'application/json',
        'Cache-Control': 'no-store'
      })
      reply.on('error', () => res.destroy())
      reply.pipe(res)
    })
    outgoing.setTimeout(35000, () => outgoing.destroy())
    outgoing.on('error', () => {
      if (res.headersSent) res.destroy()
      else respond(res, 503, 'SERVICE_UNAVAILABLE')
    })
    req.on('error', () => outgoing.destroy())
    res.on('close', () => { if (!res.writableFinished) outgoing.destroy() })
    req.pipe(outgoing)
  }

  return createServer({requestTimeout: 35000, headersTimeout: 5000}, (req, res) => {
    handle(req, res).catch(() => {
      if (res.headersSent) res.destroy()
      else respond(res, 503, 'SERVICE_UNAVAILABLE')
    })
  })
}

if (require.main === module) {
  const [host, rawPrefix, rawPort] = process.argv.slice(2)
  const prefix = Number(rawPrefix)
  const port = Number(rawPort)
  if (!host?.startsWith('192.168.') || !isIPv4(host) ||
      !Number.isInteger(prefix) || prefix < 16 || prefix > 30 ||
      !Number.isInteger(port) || port < 1024 || port > 65535) {
    throw new Error('Provide a 192.168.x.x host address, its actual subnet prefix and a valid port')
  }
  const relay = createPhonePreview(host, prefix)
  relay.listen(port, host, () => console.log(`Phone preview listening on ${host}:${port} for subnet ${host}/${prefix}`))
}

module.exports = {createPhonePreview}
