const fs = require('node:fs')
const path = require('node:path')

const source = path.resolve(__dirname, '../src')
const output = path.resolve(__dirname, '../miniprogram')
const base = process.env.TODAYEAT_MINIAPP_API_BASE ?? ''
const appid = process.env.TODAYEAT_MINIAPP_APP_ID ?? 'touristappid'
const localSession = process.env.TODAYEAT_MINIAPP_LOCAL_SESSION ?? ''
if (localSession) {
  if (!['approved', 'denied'].includes(localSession) || !/^http:\/\/127\.0\.0\.1:\d+\/api\/v1$/.test(base)) {
    throw new Error('Local session builds require approved/denied and a loopback HTTP API URL')
  }
} else if (base && !/^https:\/\/[a-z0-9.-]+(?::\d+)?\/api\/v1$/i.test(base)) {
  throw new Error('TODAYEAT_MINIAPP_API_BASE must be an HTTPS URL ending in /api/v1')
}
if (!/^(touristappid|wx[a-f0-9]{16})$/i.test(appid)) {
  throw new Error('Invalid miniapp AppID')
}

function copyNativeAssets(directory) {
  for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
    const asset = path.join(directory, entry.name)
    if (entry.isDirectory()) {
      copyNativeAssets(asset)
    } else if (/\.(json|wxml|wxss)$/.test(entry.name)) {
      const destination = path.join(output, path.relative(source, asset))
      fs.mkdirSync(path.dirname(destination), { recursive: true })
      fs.copyFileSync(asset, destination)
    }
  }
}

copyNativeAssets(source)
fs.writeFileSync(path.join(output, 'project.config.json'), JSON.stringify({
  appid,
  compileType: 'miniprogram',
  miniprogramRoot: './',
  projectname: 'todayeat',
  setting: { urlCheck: !localSession, es6: true }
}, null, 2))
const code = localSession ? `local-${localSession}` : ''
fs.writeFileSync(path.join(output, 'services/environment.js'),
  `exports.apiBase = ${JSON.stringify(base)}\nexports.localLoginCode = ${JSON.stringify(code)}\n`)
