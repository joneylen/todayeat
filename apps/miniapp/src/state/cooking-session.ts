import { Cooking } from './cooking'
import { image, imagePath, token, returnToEntry } from './active-flow'

let cooking: Cooking | undefined

export function currentCooking(): Cooking | undefined {
  if (!image || !token) return undefined
  if (cooking?.image !== image) cooking = new Cooking(image, token, returnToEntry, Date.now, undefined, imagePath)
  return cooking
}
