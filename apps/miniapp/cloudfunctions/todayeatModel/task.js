const crypto = require('node:crypto')

const MODELS = Object.freeze({
  RECOGNIZE: 'hy4-flash',
  GENERATE: 'deepseek-v4.1-flash',
  RETRY: 'deepseek-v4.1-flash',
  REPLACE: 'deepseek-v4.1-flash'
})
const APP_ID = 'wx3d07daa33a436854'
const KINDS = new Set(Object.keys(MODELS))

function modelFor(kind) {
  return Object.prototype.hasOwnProperty.call(MODELS, kind) ? MODELS[kind] : null
}

function hmac(secret, canonical) {
  return crypto.createHmac('sha256', secret).update(canonical, 'utf8').digest('hex')
}

function sha256Hex(bytes) {
  return crypto.createHash('sha256').update(bytes).digest('hex')
}

function same(left, right) {
  if (typeof left !== 'string' || typeof right !== 'string') return false
  const a = Buffer.from(left)
  const b = Buffer.from(right)
  return a.length === b.length && crypto.timingSafeEqual(a, b)
}

function ticketCanonical(task) {
  return ['todayeat-task-v1', task.taskId, task.operationId, task.attemptId, task.kind, task.model,
    task.inputDigest, String(task.expiresAt), task.appId].join('\n')
}

function resultCanonical(result) {
  return ['todayeat-result-v1', result.taskId, result.operationId, result.kind, result.model, result.inputDigest,
    result.outputDigest, result.failure || '', String(result.expiresAt)].join('\n')
}

function verifyTicket(secret, task, now) {
  if (!task || typeof task !== 'object') return 'INVALID_TASK'
  if (!KINDS.has(task.kind) || task.model !== modelFor(task.kind) || task.appId !== APP_ID) return 'INVALID_TASK'
  if (!Number.isFinite(task.expiresAt) || now >= task.expiresAt) return 'TIMEOUT'
  const expected = hmac(secret, ticketCanonical(task))
  return same(task.signature, expected) ? '' : 'BAD_SIGNATURE'
}

function recognitionPrompt() {
  return '只识别图片中可见的可食用食材。只输出 JSON：{"items":["食材名"]}。不要猜测未见食材，不要输出解释。无食材时 items 为空数组。每项不超过 20 字。'
}

function recipePrompt(items) {
  return [
    '根据给定食材生成一道菜，只输出 JSON，不要解释。',
    '结构：{"name":"菜名","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2 个"}],"steps":[{"method":"SIMMER","ingredientKeys":["egg"]}]}。',
    'method 只能是 SIMMER、STEAM、FRY、MIX、PREPARE。',
    '主料 name 必须来自最终清单；非主料只能是盐、食用油、酱油、生抽、老抽、醋、料酒、白糖、淀粉、胡椒粉、花椒、辣椒粉、清水。',
    'amount 必须带单位。steps 必须引用已列 key。',
    `最终清单：${items.join('、')}`
  ].join('')
}

function extractJson(text) {
  const trimmed = String(text || '').trim().replace(/^```(?:json)?\s*/i, '').replace(/\s*```$/, '')
  const start = trimmed.indexOf('{')
  const end = trimmed.lastIndexOf('}')
  if (start < 0 || end <= start) throw new Error('SCHEMA')
  return JSON.parse(trimmed.slice(start, end + 1))
}

function readModelText(response) {
  if (typeof response === 'string') return response
  if (!response || typeof response !== 'object') throw new Error('EMPTY')
  const content = response.choices && response.choices[0] && response.choices[0].message
    ? response.choices[0].message.content : undefined
  const text = typeof content === 'string' ? content : typeof response.text === 'string' ? response.text : ''
  if (!text.trim()) throw new Error('EMPTY')
  return text
}

function itemsDigest(items) {
  return sha256Hex(Buffer.from(items.join('\u001f'), 'utf8'))
}

function canonical(value) {
  if (value === null || value === undefined) return 'null'
  if (Array.isArray(value)) return '[' + value.map(canonical).join(',') + ']'
  if (typeof value === 'object') {
    return '{' + Object.keys(value).sort().map(key => JSON.stringify(key) + ':' + canonical(value[key])).join(',') + '}'
  }
  if (typeof value === 'string') return JSON.stringify(value)
  if (typeof value === 'boolean') return value ? 'true' : 'false'
  if (typeof value === 'number' && Number.isFinite(value)) return String(value)
  return 'null'
}

function signResult(secret, task, output, failure) {
  const outputDigest = output == null ? sha256Hex(Buffer.alloc(0)) : sha256Hex(Buffer.from(canonical(output), 'utf8'))
  const result = {
    taskId: task.taskId,
    operationId: task.operationId,
    kind: task.kind,
    model: task.model,
    inputDigest: task.inputDigest,
    output: output == null ? null : output,
    failure: failure || '',
    outputDigest,
    expiresAt: task.expiresAt
  }
  result.signature = hmac(secret, resultCanonical(result))
  return result
}

module.exports = {
  MODELS, APP_ID, modelFor, hmac, sha256Hex, same, verifyTicket, recognitionPrompt, recipePrompt,
  extractJson, readModelText, itemsDigest, signResult, ticketCanonical, resultCanonical, canonical
}
