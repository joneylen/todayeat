import { returnToEntry } from '../../state/active-flow'
import { currentCooking } from '../../state/cooking-session'

Page({
  data: {
    visible: false, items: [] as string[], input: '', busy: '', message: '',
    editable: false, checking: false, limited: false
  },

  onLoad() {
    const flow = currentCooking()
    if (!flow) {
      wx.navigateBack()
      return
    }
    if (!flow.editable && !flow.checking && !flow.result && !flow.message && !flow.busy) void flow.recognize()
  },

  onShow() {
    this.setData({ visible: true })
    currentCooking()?.subscribe(() => this.refresh())
    this.refresh()
  },

  onHide() {
    this.setData({ visible: false })
    currentCooking()?.subscribe()
  },

  onUnload() { currentCooking()?.subscribe() },

  refresh() {
    const flow = currentCooking()
    if (!flow || !this.data.visible) return
    if (flow.page === 'recipe') {
      this.setData({ visible: false })
      wx.redirectTo({url: '/pages/recipe/index', fail: () => this.setData({visible: true, message: '菜谱已就绪，请再次打开。'})})
      return
    }
    this.setData({items: flow.items, busy: flow.busy, message: flow.message,
      editable: flow.editable, checking: flow.checking, limited: flow.limited},
    () => { if (this.data.visible && !this.data.busy) flow.shown() })
  },

  input(event: WechatMiniprogram.Input) { this.setData({input: event.detail.value}) },

  add() {
    const flow = currentCooking()
    if (!flow) return
    const previous = flow.items.length
    flow.add(this.data.input)
    if (flow.items.length !== previous) this.setData({input: ''})
  },

  remove(event: WechatMiniprogram.TouchEvent) {
    currentCooking()?.remove(Number(event.currentTarget.dataset.index))
  },

  recognize() { void currentCooking()?.recognize() },
  generate() { void currentCooking()?.generate() },
  check() { void currentCooking()?.check() },
  reselect() { returnToEntry('请重新选择食材图片。') }
})
