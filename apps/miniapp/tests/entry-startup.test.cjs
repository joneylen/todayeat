const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const { test } = require('node:test')

test('入口先注册，初始化失败仍显示正文并保留重试操作', async () => {
  const output = process.env.TODAYEAT_MINIAPP_OUTPUT ?? 'target/test'
  const code = fs.readFileSync(require.resolve(`../${output}/pages/entry/index.js`), 'utf8')
  let page
  let dependencyLoads = 0
  vm.runInNewContext(code, {
    Page(config) { page = { ...config, setData(update) { Object.assign(this.data, update) } } },
    require() { dependencyLoads++; throw new Error('synthetic module startup failure') }
  })
  assert.equal(dependencyLoads, 0)
  assert.equal(page.data.title, '正在登录')
  await page.onLoad()
  assert.equal(page.data.title, '登录失败')
  assert.equal(page.data.status, 'failed')
  const afterLoad = dependencyLoads
  assert.ok(afterLoad > 0)
  await page.signIn()
  assert.ok(dependencyLoads > afterLoad)
})
