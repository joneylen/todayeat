import { Cooking } from './cooking'
import { image, imagePath, token, returnToEntry } from './active-flow'

let cooking: Cooking | undefined

export function currentCooking(): Cooking | undefined {
  if (!image || !token) return undefined
  if (cooking?.image !== image) {
    const sourceImage = image
    cooking = new Cooking(sourceImage, token, notice => {
      if (image === sourceImage) returnToEntry(notice)
    }, Date.now, undefined, imagePath)
  }
  return cooking
}
