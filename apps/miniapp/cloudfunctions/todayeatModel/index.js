const cloud = require('wx-server-sdk')
const https = require('node:https')
const {
  APP_ID, sha256Hex, verifyTicket, recognitionPrompt, recipePrompt,
  extractJson, readModelText, itemsDigest, signResult, modelFor, canonical, prioritizeCommonDishes
} = require('./task')

cloud.init({ env: cloud.DYNAMIC_CURRENT_ENV, timeout: 60000 })

const CDN_HOST = /(^|\.)((tcb\.qcloud\.la)|(tencentcloudapi\.com)|(qcloud\.com)|(myqcloud\.com))$/i
const WECHAT_TEMP_CDN_HOST = 'vweixinf.tc.qq.com'
const WECHAT_TEMP_CDN_TLS_HOST = 'wxapp.tc.qq.com'
const MODEL_TIMEOUT_CODES = new Set(['ETIMEDOUT', 'ESOCKETTIMEDOUT'])
const RECOGNITION_RETURN_MS = 500
const RECIPE_RETURN_MS = 3_000

function fail(code) {
  return { ok: false, code }
}

function readSecret() {
  const secret = process.env.TODAYEAT_MODEL_TASK_SECRET || ''
  return secret.length >= 32 ? secret : ''
}

function decodeImage(event) {
  if (typeof event.imageBase64 === 'string' && event.imageBase64) {
    const raw = event.imageBase64.replace(/^data:image\/[a-zA-Z0-9.+-]+;base64,/, '')
    return Buffer.from(raw, 'base64')
  }
  return null
}

function download(url, expiresAt) {
  return new Promise((resolve, reject) => {
    let parsed
    try { parsed = new URL(url) } catch { reject(new Error('IMAGE_ORIGIN')); return }
    // This HTTPS endpoint serves the temporary files created by the legacy WeChat CDN host.
    if (parsed.hostname === WECHAT_TEMP_CDN_HOST && !parsed.port && ['http:', 'https:'].includes(parsed.protocol)) {
      parsed.protocol = 'https:'
      parsed.hostname = WECHAT_TEMP_CDN_TLS_HOST
    }
    if (parsed.protocol !== 'https:' || parsed.port || parsed.username || parsed.password ||
        !(parsed.hostname === WECHAT_TEMP_CDN_TLS_HOST || CDN_HOST.test(parsed.hostname))) {
      reject(new Error('IMAGE_ORIGIN'))
      return
    }
    const request = https.get(parsed, response => {
      if (response.statusCode !== 200) {
        response.resume()
        reject(new Error('IMAGE_HTTP'))
        return
      }
      const chunks = []
      let size = 0
      response.on('data', chunk => {
        size += chunk.length
        if (size > 8 * 1024 * 1024) {
          response.destroy()
          reject(new Error('IMAGE_SIZE'))
          return
        }
        chunks.push(chunk)
      })
      response.on('end', () => size ? resolve(Buffer.concat(chunks)) : reject(new Error('IMAGE_SIZE')))
      response.on('error', () => reject(new Error('IMAGE_DOWNLOAD')))
    })
    const timer = setTimeout(() => request.destroy(new Error('TIMEOUT')), Math.max(0, expiresAt - Date.now()))
    request.on('close', () => clearTimeout(timer))
    request.on('error', error => reject(new Error(error.message === 'TIMEOUT' ? 'TIMEOUT' : 'IMAGE_DOWNLOAD')))
  })
}

async function imageBytes(event, expiresAt) {
  const inline = decodeImage(event)
  if (inline && inline.length) return inline
  if (typeof event.imageUrl === 'string' && event.imageUrl) return download(event.imageUrl, expiresAt)
  throw new Error('IMAGE_MISSING')
}

exports.main = async (event, context) => {
  const secret = readSecret()
  if (!secret) return fail('UNAVAILABLE')
  const wxContext = cloud.getWXContext()
  if (!wxContext || wxContext.APPID !== APP_ID || !wxContext.OPENID) return fail('IDENTITY')
  const task = event && event.task
  const rejected = verifyTicket(secret, task, Date.now())
  if (rejected) return fail(rejected)
  if (event.model || event.prompt || event.messages) return fail('INVALID_TASK')
  const modelName = modelFor(task.kind)
  if (!modelName) return fail('INVALID_TASK')

  const db = cloud.database()
  const collection = db.collection('todayeat_model_task')
  try {
    await collection.add({
      data: {
        _id: task.taskId,
        state: 'RUNNING',
        operationId: task.operationId,
        inputDigest: task.inputDigest,
        createdAt: Date.now()
      }
    })
  } catch (error) {
    const existing = await collection.doc(task.taskId).get().catch(() => null)
    const row = existing && existing.data
    if (row && row.state === 'DONE' && row.result) return { ok: true, result: row.result, replayed: true }
    if (row && row.state === 'RUNNING') return fail('IN_PROGRESS')
    return fail('REPLAY')
  }

  let output = null
  let failure = ''
  let stage = 'INPUT'
  let modelStartedAt
  try {
    let content
    const recognizing = task.kind === 'RECOGNIZE'
    if (recognizing) {
      const bytes = await imageBytes(event, task.expiresAt)
      if (sha256Hex(bytes) !== task.inputDigest) throw new Error('IMAGE_DIGEST')
      const mime = bytes[0] === 0x89 ? 'image/png' : 'image/jpeg'
      content = [
        { type: 'text', text: recognitionPrompt() },
        { type: 'image_url', image_url: { url: `data:${mime};base64,${bytes.toString('base64')}` } }
      ]
    } else {
      const context = event.context
      if (context && typeof context === 'object' && !Array.isArray(context)) {
        if (sha256Hex(Buffer.from(canonical(context), 'utf8')) !== task.inputDigest) throw new Error('DIGEST')
        content = recipePrompt(context)
      } else {
        const items = Array.isArray(event.items) ? event.items.map(item => String(item)) : []
        if (!items.length || itemsDigest(items) !== task.inputDigest) throw new Error('DIGEST')
        content = recipePrompt(items)
      }
    }
    stage = 'MODEL_REQUEST'
    modelStartedAt = Date.now()
    const returnBudget = recognizing ? RECOGNITION_RETURN_MS : RECIPE_RETURN_MS
    const remaining = task.expiresAt - modelStartedAt - returnBudget
    if (remaining <= 0) throw new Error('TIMEOUT')
    const userCloud = cloud.createNewInstance({
      env: cloud.DYNAMIC_CURRENT_ENV,
      user: { event, context },
      timeout: remaining
    })
    const model = userCloud.ai().createModel('cloudbase')
    const request = { model: modelName, messages: [{ role: 'user', content }] }
    if (recognizing) request.thinking = { type: 'disabled' }
    let timer
    const response = await Promise.race([
      model.generateText(request),
      new Promise((_, reject) => { timer = setTimeout(() => reject(new Error('TIMEOUT')), remaining) })
    ]).finally(() => clearTimeout(timer))
    stage = 'MODEL_TEXT'
    const text = readModelText(response)
    stage = 'MODEL_JSON'
    output = extractJson(text)
    if (!recognizing) output = prioritizeCommonDishes(output, event.context?.items)
  } catch (error) {
    const message = error && error.message ? error.message : 'MODEL'
    const imageFailure = ['IMAGE_MISSING', 'IMAGE_ORIGIN', 'IMAGE_HTTP', 'IMAGE_SIZE', 'IMAGE_DOWNLOAD', 'IMAGE_DIGEST'].includes(message)
    const sdkTimeout = stage === 'MODEL_REQUEST' && MODEL_TIMEOUT_CODES.has(error?.code)
    failure = message === 'TIMEOUT' || sdkTimeout ? 'TIMEOUT' : message === 'DIGEST' || imageFailure ? 'VALIDATION' : 'MODEL'
    if (imageFailure) console.warn('recognition input rejected', { taskId: task.taskId, stage: message })
    if (modelStartedAt !== undefined) console.warn('model task failed', {
      taskId: task.taskId, stage, failure, elapsedMs: Date.now() - modelStartedAt
    })
    output = null
  }

  const result = signResult(secret, task, output, failure)
  await collection.doc(task.taskId).update({
    data: { state: 'DONE', result, finishedAt: Date.now() }
  })
  return { ok: true, result, replayed: false }
}
