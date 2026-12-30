const MAX_BYTES = 8 * 1024 * 1024
const MAX_PIXELS = 16_000_000

export const INVALID_IMAGE = '请选择有效的 JPEG 或 PNG 图片。'
export const LARGE_IMAGE = '图片超过 8 MiB 或 1600 万像素，请重新选择。'

export async function validateSelection(image: { tempFilePath: string; size: number }): Promise<string> {
  if (!Number.isFinite(image.size) || image.size <= 0) throw new Error(INVALID_IMAGE)
  if (image.size > MAX_BYTES) throw new Error(LARGE_IMAGE)
  const info = await new Promise<WechatMiniprogram.GetImageInfoSuccessCallbackResult>((resolve, reject) => {
    wx.getImageInfo({
      src: image.tempFilePath,
      success: resolve,
      fail: () => reject(new Error(INVALID_IMAGE))
    })
  })
  if (!['jpeg', 'jpg', 'png'].includes(info.type.toLowerCase()) ||
      !Number.isSafeInteger(info.width) || !Number.isSafeInteger(info.height) ||
      info.width < 1 || info.height < 1) throw new Error(INVALID_IMAGE)
  if (info.width * info.height > MAX_PIXELS) throw new Error(LARGE_IMAGE)
  return image.tempFilePath
}
