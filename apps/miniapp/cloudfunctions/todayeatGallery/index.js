const cloud = require('wx-server-sdk')
const COS = require('cos-nodejs-sdk-v5')
const https = require('node:https')
const fs = require('node:fs')
const path = require('node:path')
const {run, validTicket, format} = require('./job')
const {findCommons} = require('./commons')

cloud.init({env: cloud.DYNAMIC_CURRENT_ENV, timeout: 150000})

function download(address, hosts, {limit = 8 * 1024 * 1024, timeout = 15000, headers} = {}) {
  const url = new URL(address)
  const officialCos = /^[a-z0-9-]+\.cos\.[a-z0-9-]+\.myqcloud\.com$/i.test(url.hostname)
  if (url.protocol !== 'https:' || url.username || url.password || url.port
      || !(hosts.includes(url.hostname) || officialCos)) {
    throw new Error('IMAGE_ORIGIN')
  }
  return new Promise((resolve, reject) => {
    const request = https.get(url, {headers}, response => {
      if (response.statusCode !== 200) {
        response.resume()
        reject(new Error('IMAGE_HTTP'))
        return
      }
      const chunks = []
      let size = 0
      response.on('data', chunk => {
        size += chunk.length
        if (size > limit) {
          request.destroy(new Error('IMAGE_SIZE'))
        } else {
          chunks.push(chunk)
        }
      })
      response.on('error', reject)
      response.on('end', () => resolve(Buffer.concat(chunks)))
    })
    const deadline = setTimeout(() => request.destroy(new Error('IMAGE_TIMEOUT')), timeout)
    request.on('error', reject)
    request.on('close', () => clearTimeout(deadline))
  })
}

exports.main = async (event, context) => {
  const settings = path.join(__dirname, 'runtime.private.json')
  const env = fs.existsSync(settings) ? {...JSON.parse(fs.readFileSync(settings, 'utf8')), ...process.env} : process.env
  const {APPID, OPENID, ENV} = cloud.getWXContext()
  const automatic = event?.mode === 'auto'
  const secret = env.TODAYEAT_GALLERY_CLOUD_KEY || ''
  if (APPID !== 'wx3d07daa33a436854' || ENV !== env.TODAYEAT_GALLERY_ENV
      || !OPENID || (!automatic && env.TODAYEAT_GALLERY_OPERATOR_OPENID && OPENID !== env.TODAYEAT_GALLERY_OPERATOR_OPENID)) {
    return {ok: false, code: 'FORBIDDEN'}
  }
  if (secret.length < 32 || !validTicket(event?.ticket, secret, Date.now(), automatic)) {
    return {ok: false, code: 'INVALID_TICKET'}
  }
  const Bucket = env.TODAYEAT_GALLERY_BUCKET || ''
  const Region = env.TODAYEAT_GALLERY_REGION || env.TENCENTCLOUD_REGION || context?.tencentcloud_region || ''
  const hosts = (env.TODAYEAT_GALLERY_IMAGE_HOSTS || '').split(',').map(value => value.trim()).filter(Boolean)
  if (!/^[a-z0-9-]+-\d+$/.test(Bucket) || !/^[a-z0-9-]+$/.test(Region)
      || !env.TENCENTCLOUD_SECRETID || !env.TENCENTCLOUD_SECRETKEY
      || !env.TENCENTCLOUD_SESSIONTOKEN) return {ok: false, code: 'STORAGE_UNCONFIGURED'}
  const cos = new COS({SecretId: env.TENCENTCLOUD_SECRETID, SecretKey: env.TENCENTCLOUD_SECRETKEY,
    SecurityToken: env.TENCENTCLOUD_SESSIONTOKEN, Protocol: 'https:'})
  const object = (operation, Key, options = {}) => new Promise((resolve, reject) => {
    cos[operation]({Bucket, Region, Key, ...options}, (error, value) => error ? reject(error) : resolve(value))
  })
  let stage = 'STORAGE'
  try {
    // COS conditional writes are effective only if the bound bucket has versioning disabled.
    const versioning = await new Promise((resolve, reject) => {
      cos.getBucketVersioning({Bucket, Region}, (error, value) => error ? reject(error) : resolve(value))
    })
    if (!versioning?.VersioningConfiguration || versioning.VersioningConfiguration.Status) {
      return {ok: false, code: 'BUCKET_VERSIONING_UNSAFE'}
    }
    const userCloud = cloud.createNewInstance({env: cloud.DYNAMIC_CURRENT_ENV, user: {event, context},
      timeout: automatic ? 120000 : 150000})
    const referencePath = path.join(__dirname, 'ingredient-style.jpg')
    if (event?.ticket?.kind === 'INGREDIENT' && !fs.existsSync(referencePath)) {
      return {ok: false, code: 'REFERENCE_UNCONFIGURED'}
    }
    const result = await run(event?.ticket, {
      secret, automatic,
      autoModelEnabled: env.TODAYEAT_GALLERY_AUTO_IMAGE_ENABLED !== 'false',
      prefix: 'cloud://' + ENV + '.' + Bucket + '/',
      freeUntil: Date.parse(env.TODAYEAT_GALLERY_FREE_UNTIL || ''),
      freeEvidence: env.TODAYEAT_GALLERY_FREE_EVIDENCE,
      retryKeys: (env.TODAYEAT_GALLERY_RETRY_KEYS || '').split(',').filter(key => /^[0-9a-f]{64}$/.test(key)),
      reference: event?.ticket?.kind === 'INGREDIENT'
        ? 'data:image/jpeg;base64,' + fs.readFileSync(referencePath).toString('base64') : undefined,
      recoverOnly: event?.recoverOnly === true
    }, {
      now: Date.now,
      exists: async path => {
        try { await object('headObject', path); return true } catch (error) {
          if (error.statusCode === 404) return false
          throw error
        }
      },
      read: async path => {
        try {
          const reply = await object('getObject', path)
          return JSON.parse(reply.Body.toString())
        } catch (error) {
          if (error.statusCode === 404) return null
          throw error
        }
      },
      insert: async (path, value) => {
        try {
          await object('putObject', path, {Body: Buffer.from(JSON.stringify(value)),
            Headers: {'x-cos-forbid-overwrite': 'true'}, ContentType: 'application/json'})
          return true
        } catch (error) {
          if (error.statusCode === 409 && error.code === 'FileAlreadyExists') return false
          throw error
        }
      },
      generate: input => {
        stage = 'MODEL'
        return userCloud.ai().createImageModel('cloudbase').generateImage(input)
      },
      findWeb: name => {
        stage = 'COMMONS'
        const headers = {'User-Agent': env.TODAYEAT_GALLERY_COMMONS_USER_AGENT || 'TodayEatGallery/1.0 (WeChat todayeat)'}
        return findCommons(name, {
          query: async url => JSON.parse((await download(url, ['commons.wikimedia.org'],
            {limit: 1024 * 1024, timeout: 4500, headers})).toString('utf8')),
          download: (url, hosts) => download(url, hosts, {timeout: 3500, headers}),
          format
        })
      },
      download: url => {
        stage = 'DOWNLOAD'
        return download(url, hosts)
      },
      upload: async (cloudPath, fileContent) => {
        stage = 'UPLOAD'
        return (await cloud.uploadFile({cloudPath, fileContent})).fileID
      }
    })
    if (!result.ok && result.code === 'OUTCOME_UNKNOWN') console.warn('gallery model outcome is unknown')
    return result
  } catch (error) {
    console.warn('gallery cloud or storage operation did not complete')
    const detail = String(error?.code || error?.errCode || '')
    return {ok: false, code: 'OUTCOME_UNKNOWN', stage,
      detail: /^[a-zA-Z0-9_.-]{1,100}$/.test(detail) ? detail : 'UNCLASSIFIED'}
  }
}
