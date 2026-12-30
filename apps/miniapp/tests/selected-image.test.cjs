const assert = require('node:assert/strict')
const { test } = require('node:test')
const output = process.env.TODAYEAT_MINIAPP_OUTPUT ?? 'target/test'
const { INVALID_IMAGE, LARGE_IMAGE, validateSelection } = require(`../${output}/services/selected-image.js`)

test('选图接受 JPEG/PNG 边界，拒绝超限、坏格式与读取失败', async () => {
  const previous = global.wx
  let info = { width: 4000, height: 4000, type: 'png' }
  let metadataReads = 0
  global.wx = {
    getImageInfo({ success, fail }) {
      metadataReads++
      if (info) success(info)
      else fail()
    }
  }
  try {
    const selected = { tempFilePath: 'wxfile://fixture.png', size: 8 * 1024 * 1024 }
    assert.equal(await validateSelection(selected), selected.tempFilePath)
    await assert.rejects(validateSelection({ ...selected, size: selected.size + 1 }), { message: LARGE_IMAGE })
    assert.equal(metadataReads, 1)
    info = { ...info, width: 4001 }
    await assert.rejects(validateSelection(selected), { message: LARGE_IMAGE })
    info = { width: 100, height: 100, type: 'webp' }
    await assert.rejects(validateSelection(selected), { message: INVALID_IMAGE })
    info = { width: 100, height: 100, type: 'jpeg' }
    assert.equal(await validateSelection(selected), selected.tempFilePath)
    info = undefined
    await assert.rejects(validateSelection(selected), { message: INVALID_IMAGE })
  } finally {
    if (previous) global.wx = previous
    else delete global.wx
  }
})
