const {createHash, createHmac, timingSafeEqual} = require('node:crypto')

const MODEL = 'hy-image-v3.5-preview'
const KEY = /^[0-9a-f]{64}$/
const REQUEST_ID = /^[a-zA-Z0-9_:-]{1,128}$/
const NAME = /^[\p{L}\p{N}（）()·、 +\-]{1,64}$/u
const INGREDIENT_DETAILS = new Map([
  ['小葱', '细长的中空青绿叶与白色葱白，排除香菜、阔叶和分裂叶'],
  ['西葫芦', '细长的浅绿圆柱形西葫芦，带短粗瓜柄，可见淡白色切面，排除圆形番茄及番茄花萼'],
  ['鸡蛋', '完整带壳的鸡蛋，蛋壳为灰白色或浅褐色']
])

function signature(secret, value) {
  return createHmac('sha256', secret).update(value).digest('hex')
}

function validTicket(ticket, secret, now, automatic = false) {
  if (!ticket || !KEY.test(ticket.key) || !KEY.test(ticket.signature)
      || !['INGREDIENT', 'RECIPE'].includes(ticket.kind) || typeof ticket.name !== 'string'
      || !NAME.test(ticket.name) || !Number.isSafeInteger(ticket.expires)
      || ticket.expires <= Math.floor(now / 1000) || ticket.expires > Math.floor(now / 1000) + 300) return false
  const identity = [ticket.kind, ticket.name].join('\n')
  if (createHash('sha256').update(identity).digest('hex') !== ticket.key) return false
  const expected = signature(secret, [automatic ? 'auto-ticket' : 'ticket', ticket.key, identity, ticket.expires].join('\n'))
  return timingSafeEqual(Buffer.from(expected, 'hex'), Buffer.from(ticket.signature, 'hex'))
}

function format(bytes) {
  if (bytes.length > 8 * 1024 * 1024) return undefined
  if (bytes.subarray(0, 8).equals(Buffer.from('89504e470d0a1a0a', 'hex'))) return 'png'
  if (bytes.subarray(0, 3).equals(Buffer.from('ffd8ff', 'hex'))
      && bytes.subarray(-2).equals(Buffer.from('ffd9', 'hex'))) return 'jpg'
}

async function run(ticket, config, deps) {
  const {secret, prefix, automatic} = config
  const now = deps.now()
  if (secret.length < 32 || !validTicket(ticket, secret, now, automatic)) return {ok: false, code: 'INVALID_TICKET'}
  const retry = (config.retryKeys || []).includes(ticket.key)
  const attemptKey = ticket.key + (automatic ? '-auto' : retry ? '-r1' : '')
  const path = 'todayeat-gallery/' + attemptKey
  const readyPath = 'todayeat-gallery-state/' + attemptKey + '.json'
  const claimPath = 'todayeat-gallery-state/' + attemptKey + '.claim'
  const done = async () => {
    const saved = await deps.read(readyPath)
    if (!saved || ![path + '.png', path + '.jpg'].includes(saved.path)
        || !REQUEST_ID.test(saved.requestId || '') || !Number.isSafeInteger(saved.elapsedMs) || saved.elapsedMs < 0
        || !await deps.exists(saved.path)) return {ok: false, code: 'OUTCOME_UNKNOWN'}
    const fileId = prefix + saved.path
    const {requestId, elapsedMs} = saved
    const signed = signature(secret, [automatic ? 'auto-receipt' : 'receipt', ticket.key, fileId, requestId, elapsedMs].join('\n'))
    return {ok: true, receipt: {fileId, requestId, elapsedMs, signature: signed}}
  }
  if (await deps.exists(claimPath)) return done()
  if (config.recoverOnly) return {ok: false, code: 'NOT_STARTED'}
  const verifiedBatch = config.freeEvidence && config.freeUntil > now && config.freeUntil <= now + 24 * 60 * 60 * 1000
  if (!automatic && !verifiedBatch) {
    return {ok: false, code: 'FREE_QUOTA_UNVERIFIED'}
  }
  if (!automatic && ticket.kind === 'INGREDIENT' && !config.reference?.startsWith('data:image/jpeg;base64,')) {
    return {ok: false, code: 'REFERENCE_UNCONFIGURED'}
  }
  // The storage conditional write is the durable, cross-invocation claim.
  const claimed = await deps.insert(claimPath, {time: now})
  if (!claimed) return done()
  const web = automatic ? await deps.findWeb(ticket.name, ticket.kind).catch(() => undefined) : undefined
  if (!web && automatic && config.autoModelEnabled === false) return {ok: false, code: 'IMAGE_MODEL_DISABLED'}
  const acquired = web || await generatePhoto(ticket, config, deps)
  if (acquired.code) return {ok: false, ...acquired}
  const {bytes, requestId} = acquired
  const extension = format(bytes)
  if (!extension) return {ok: false, code: 'IMAGE_INVALID'}
  const cloudPath = path + '.' + extension
  const elapsedMs = deps.now() - now
  if (!await deps.insert(readyPath, {path: cloudPath, requestId, elapsedMs})) {
    return {ok: false, code: 'OUTCOME_UNKNOWN'}
  }
  const fileId = await deps.upload(cloudPath, bytes)
  if (fileId !== prefix + cloudPath) return {ok: false, code: 'STORAGE_MISMATCH'}
  return done()
}

async function generatePhoto(ticket, config, deps) {
  const subject = ticket.kind === 'INGREDIENT'
    ? '单品食材商品图。只出现名称所指的一种食材，无摆盘点缀、配菜、装饰叶、包装、调味料和其他物品'
    : '中国家常菜烹饪完成后的写真，一盘成品，忠实呈现这道菜特有的食材形态、刀工与烹调颜色'
  const hasReference = ticket.kind === 'INGREDIENT' && config.reference?.startsWith('data:image/jpeg;base64,')
  const style = hasReference
    ? '。参考图仅用于布光、布景与构图，最终只保留目标单品，不能复制参考图中的食材' : ''
  const detail = ticket.kind === 'INGREDIENT' ? INGREDIENT_DETAILS.get(ticket.name) : undefined
  const content = [{type: 'text', text: subject + '。主题名称：' + ticket.name
    + '。自然光，主体居中' + style + (detail ? '。' + detail : '') + '。'}]
  if (hasReference) {
    content.push({type: 'image_url', image_url: {url: config.reference}})
  }
  const response = await deps.generate({
    model: MODEL, size: '1024x1024', footnote: 'AI示意图',
    messages: [{role: 'user', content}]
  })
  const image = response?.choices?.[0]?.delta?.image
  const requestId = response?.request_id || response?.id
  if (!image?.url || !REQUEST_ID.test(requestId || '')) {
    const detail = String(response?.error?.code || 'MODEL_EMPTY_RESULT')
    return {code: 'OUTCOME_UNKNOWN', stage: 'MODEL',
      detail: /^[a-zA-Z0-9_.-]{1,100}$/.test(detail) ? detail : 'MODEL_ERROR'}
  }
  return {bytes: await deps.download(image.url), requestId}
}

module.exports = {run, validTicket, format}
