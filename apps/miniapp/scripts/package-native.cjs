const fs = require('node:fs')
const path = require('node:path')

const source = path.resolve(__dirname, '../src')
const output = path.resolve(__dirname, '../miniprogram')
const base = process.env.TODAYEAT_MINIAPP_API_BASE ?? ''
const appid = process.env.TODAYEAT_MINIAPP_APP_ID ?? 'touristappid'
if (base && !/^https:\/\/[a-z0-9.-]+(?::\d+)?\/api\/v1$/i.test(base)) {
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
  setting: { urlCheck: true, es6: true }
}, null, 2))
fs.writeFileSync(path.join(output, 'services/environment.js'), `exports.apiBase = ${JSON.stringify(base)}\n`)
