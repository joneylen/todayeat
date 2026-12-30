import type { Uploaded } from '../services/flow-api'

export let image: Uploaded | undefined
export let imagePath = ''
export let token: ((refresh?: boolean) => Promise<string>) | undefined
export let startedFlow: string | undefined
export let entryNotice = ''

export function beginFlow(uploaded: Uploaded, authorize: (refresh?: boolean) => Promise<string>, path = '') {
  image = uploaded
  imagePath = path
  token = authorize
}

export function markStarted(flowId: string) {
  startedFlow = flowId
}

export function returnToEntry(notice: string) {
  image = undefined
  imagePath = ''
  entryNotice = notice
  wx.navigateBack()
}

export function takeEntryNotice() {
  const notice = entryNotice
  entryNotice = ''
  return notice
}
