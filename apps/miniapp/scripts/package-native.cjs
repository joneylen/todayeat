const fs = require('node:fs')
const path = require('node:path')
const { execFileSync } = require('node:child_process')

const source = path.resolve(__dirname, '../src')
const evalConfigPath = path.resolve(__dirname, '../config/cloudbase-eval.local.json')
const evalFixtures = path.resolve(__dirname, '../eval-fixtures')
const localPreview = process.argv.includes('--local-preview')
const phonePreview = process.argv.includes('--phone-preview')
const testBuild = process.argv.includes('--test')
const evalBuild = process.argv.includes('--eval')
const cloudRunBuild = process.argv.includes('--cloud')
const cloudRunEnvId = 'todayeat-d7ggt4eagb2b40415'
const cloudRunService = 'todayeat-server'
const cloudRunApiBase = 'https://todayeat-server-377033-11-1586954990.sh.run.tcloudbase.com/api/v1'
const cloudRunBusinessEnvId = 'todayeat-dev-d8goa4p68ec12693a'
const cloudRunAppId = 'wx3d07daa33a436854'
if (cloudRunBuild && (localPreview || phonePreview || testBuild || evalBuild || process.env.TODAYEAT_MINIAPP_LOCAL_SESSION)) {
  throw new Error('Cloud run build requires its own build configuration')
}
if (phonePreview && (localPreview || testBuild || evalBuild || cloudRunBuild || process.env.TODAYEAT_MINIAPP_LOCAL_SESSION)) {
  throw new Error('Phone preview requires its own build configuration')
}
if (evalBuild && (localPreview || testBuild || phonePreview || cloudRunBuild)) {
  throw new Error('Eval verification requires its own build configuration')
}
const defaultOutput = testBuild ? 'target/test' : phonePreview ? 'target/phone-preview' : evalBuild ? 'target/eval' : cloudRunBuild ? 'target/cloud' : 'miniprogram'
const outputName = process.env.TODAYEAT_MINIAPP_OUTPUT ?? defaultOutput
if (outputName !== 'miniprogram' && !/^target\/[a-z][a-z0-9-]*$/.test(outputName)) {
  throw new Error('Miniapp output must be miniprogram or a named directory under target')
}
const output = path.resolve(__dirname, '..', outputName)
const base = process.env.TODAYEAT_MINIAPP_API_BASE ?? (localPreview ? 'http://127.0.0.1:18080/api/v1' : '')
const appid = process.env.TODAYEAT_MINIAPP_APP_ID ?? (cloudRunBuild ? cloudRunAppId : 'touristappid')
const localSession = process.env.TODAYEAT_MINIAPP_LOCAL_SESSION ?? (localPreview ? 'approved' : '')
if (phonePreview) {
  const url = new URL(base)
  if (!/^http:\/\/192\.168\.\d{1,3}\.\d{1,3}:\d+\/api\/v1$/.test(base) || !url.port) {
    throw new Error('Phone preview requires the explicit 192.168.x.x HTTP relay address and port')
  }
} else if (localSession) {
  if (!['approved', 'denied'].includes(localSession) || !/^http:\/\/127\.0\.0\.1:\d+\/api\/v1$/.test(base)) {
    throw new Error('Local session builds require approved/denied and a loopback HTTP API URL')
  }
} else if (base && !/^https:\/\/[a-z0-9.-]+(?::\d+)?\/api\/v1$/i.test(base)) {
  throw new Error('TODAYEAT_MINIAPP_API_BASE must be an HTTPS URL ending in /api/v1')
}
if (!/^(touristappid|wx[a-f0-9]{16})$/i.test(appid)) {
  throw new Error('Invalid miniapp AppID')
}

function readEvalConfig() {
  if (!fs.existsSync(evalConfigPath)) return { enabled: false, cloudbaseEnvId: '' }
  const parsed = JSON.parse(fs.readFileSync(evalConfigPath, 'utf8'))
  const enabled = parsed.enabled === true
  const cloudbaseEnvId = typeof parsed.cloudbaseEnvId === 'string' ? parsed.cloudbaseEnvId.trim() : ''
  if (cloudbaseEnvId && !/^[a-z0-9][a-z0-9-]{1,64}$/i.test(cloudbaseEnvId)) {
    throw new Error('Invalid cloudbaseEnvId in apps/miniapp/config/cloudbase-eval.local.json')
  }
  return { enabled, cloudbaseEnvId }
}

const storedEval = readEvalConfig()
if (evalBuild && (!storedEval.enabled || !storedEval.cloudbaseEnvId)) {
  throw new Error('Eval build requires enabled true and cloudbaseEnvId in apps/miniapp/config/cloudbase-eval.local.json')
}
const evalConfig = evalBuild ? storedEval : { enabled: false, cloudbaseEnvId: '' }
const businessCloud = cloudRunBuild
  ? { enabled: true, cloudbaseEnvId: cloudRunBusinessEnvId }
  : (phonePreview || localPreview) && storedEval.enabled && storedEval.cloudbaseEnvId
    ? storedEval : { enabled: false, cloudbaseEnvId: '' }

execFileSync(process.execPath, [require.resolve('typescript/bin/tsc'), '-p',
  path.resolve(__dirname, '../tsconfig.json'), '--outDir', output], { stdio: 'inherit' })

function copyNativeAssets(directory) {
  for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
    const asset = path.join(directory, entry.name)
    if (entry.isDirectory()) {
      copyNativeAssets(asset)
    } else if (/\.(json|wxml|wxss|jpg)$/.test(entry.name)) {
      const destination = path.join(output, path.relative(source, asset))
      fs.mkdirSync(path.dirname(destination), { recursive: true })
      fs.copyFileSync(asset, destination)
    }
  }
}

copyNativeAssets(source)

if (evalBuild) {
  const appJsonPath = path.join(output, 'app.json')
  const appJson = JSON.parse(fs.readFileSync(appJsonPath, 'utf8'))
  const evalPage = 'pages/eval/index'
  if (!Array.isArray(appJson.pages) || !appJson.pages.includes(evalPage)) {
    throw new Error('Eval build requires pages/eval/index in app.json')
  }
  appJson.pages = [evalPage].concat(appJson.pages.filter(page => page !== evalPage))
  fs.writeFileSync(appJsonPath, JSON.stringify(appJson, null, 2) + '\n')
}

function copyEvalFixtures(directory, relative = '') {
  if (!fs.existsSync(directory)) return
  for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
    const asset = path.join(directory, entry.name)
    const next = path.join(relative, entry.name)
    if (entry.isDirectory()) {
      copyEvalFixtures(asset, next)
    } else if (/\.(json|jpg|jpeg|png|md)$/i.test(entry.name)) {
      const destination = path.join(output, 'eval-fixtures', next)
      fs.mkdirSync(path.dirname(destination), { recursive: true })
      fs.copyFileSync(asset, destination)
    }
  }
}

copyEvalFixtures(evalFixtures)
const projectConfigPath = path.join(output, 'project.config.json')
if (!fs.existsSync(projectConfigPath)) {
  fs.writeFileSync(projectConfigPath, JSON.stringify({
    appid,
    compileType: 'miniprogram',
    miniprogramRoot: './',
    projectname: 'todayeat',
    setting: { urlCheck: !localSession && !phonePreview && !evalBuild, es6: true }
  }, null, 2))
} else if (process.env.TODAYEAT_MINIAPP_APP_ID) {
  const existing = JSON.parse(fs.readFileSync(projectConfigPath, 'utf8'))
  existing.appid = process.env.TODAYEAT_MINIAPP_APP_ID
  fs.writeFileSync(projectConfigPath, JSON.stringify(existing, null, 2) + '\n')
}
if (evalBuild) {
  const existing = JSON.parse(fs.readFileSync(projectConfigPath, 'utf8'))
  existing.condition = {
    miniprogram: {
      current: 0,
      list: [{ id: 0, name: 'eval', pathName: 'pages/eval/index', query: '', scene: null }]
    }
  }
  fs.writeFileSync(projectConfigPath, JSON.stringify(existing, null, 2) + '\n')
  const privateConfigPath = path.join(output, 'project.private.config.json')
  const privateConfig = fs.existsSync(privateConfigPath)
    ? JSON.parse(fs.readFileSync(privateConfigPath, 'utf8'))
    : { projectname: 'todayeat', setting: { urlCheck: false, es6: true, compileHotReLoad: true } }
  privateConfig.libVersion = '3.16.3'
  fs.writeFileSync(privateConfigPath, JSON.stringify(privateConfig, null, 2) + '\n')
}
const code = phonePreview ? 'local-phone-preview' : localSession ? `local-${localSession}` : ''
fs.writeFileSync(path.join(output, 'services/environment.js'),
  `exports.apiBase = ${JSON.stringify(base)}\nexports.localLoginCode = ${JSON.stringify(code)}\n` +
  `exports.evalEnabled = ${JSON.stringify(evalConfig.enabled)}\n` +
  `exports.cloudbaseEnvId = ${JSON.stringify(evalBuild ? evalConfig.cloudbaseEnvId : businessCloud.cloudbaseEnvId)}\n` +
  `exports.cloudbaseBusinessEnabled = ${JSON.stringify(businessCloud.enabled)}\n` +
  `exports.cloudbaseFunctionName = ${JSON.stringify(businessCloud.enabled ? 'todayeatModel' : '')}\n` +
  (cloudRunBuild
    ? `exports.cloudRunEnabled = true\n` +
      `exports.cloudRunEnvId = ${JSON.stringify(cloudRunEnvId)}\n` +
      `exports.cloudRunService = ${JSON.stringify(cloudRunService)}\n` +
      `exports.cloudRunApiBase = ${JSON.stringify(cloudRunApiBase)}\n`
    : ''))
if (businessCloud.enabled) {
  const cloudRoot = path.join(output, 'cloudfunctions')
  fs.cpSync(path.resolve(__dirname, '../cloudfunctions'), cloudRoot, { recursive: true })
  const project = JSON.parse(fs.readFileSync(projectConfigPath, 'utf8'))
  project.cloudfunctionRoot = 'cloudfunctions/'
  project.setting = { ...(project.setting || {}), urlCheck: false }
  fs.writeFileSync(projectConfigPath, JSON.stringify(project, null, 2) + '\n')
  const privateConfigPath = path.join(output, 'project.private.config.json')
  const privateConfig = fs.existsSync(privateConfigPath)
    ? JSON.parse(fs.readFileSync(privateConfigPath, 'utf8'))
    : { projectname: 'todayeat', setting: { urlCheck: false, es6: true } }
  privateConfig.libVersion = '3.16.3'
  fs.writeFileSync(privateConfigPath, JSON.stringify(privateConfig, null, 2) + '\n')
}
