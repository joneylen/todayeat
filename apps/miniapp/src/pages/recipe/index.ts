import { currentCooking } from '../../state/cooking-session'
import { Recipe } from '../../state/cooking'

Page({
  data: {visible: false, recipe: undefined as Recipe | undefined, busy: '', message: '',
    saved: false, checking: false, limited: false},

  onShow() {
    if (!currentCooking()) {
      wx.navigateBack()
      return
    }
    this.setData({visible: true})
    currentCooking()?.subscribe(() => this.refresh())
    this.refresh()
  },

  onHide() {
    this.setData({visible: false})
    currentCooking()?.subscribe()
  },

  onUnload() { currentCooking()?.subscribe() },

  refresh() {
    const flow = currentCooking()
    if (!flow || !this.data.visible) return
    if (flow.page === 'confirm') {
      this.setData({visible: false})
      wx.redirectTo({url: '/pages/confirm/index', fail: () => this.setData({visible: true, message: '暂时无法返回确认页。'})})
      return
    }
    this.setData({recipe: flow.result?.recipe, busy: flow.busy, message: flow.message,
      saved: flow.saved, checking: flow.checking, limited: flow.limited},
    () => { if (this.data.visible && !this.data.busy) flow.shown() })
  },

  replace() { void currentCooking()?.replace() },
  save() { void currentCooking()?.save() },
  edit() {
    const flow = currentCooking()
    if (flow && !flow.busy && !flow.checking) flow.recover()
  },
  check() { void currentCooking()?.check() }
})
