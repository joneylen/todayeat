import { returnToEntry, token } from '../../state/active-flow'
import { currentCooking } from '../../state/cooking-session'
import { GalleryBinding } from '../../services/gallery'

Page({
  data: {
    navTop: 20, navHeight: 44,
    dinerOptions: [1, 2, 3, 4, 5, 6], diners: 2, minDishes: 3, maxDishes: 4,
    thumbnails: {} as Record<string, string>,
    visible: false, items: [] as string[], input: '', busy: '', message: '',
    editable: false, checking: false, generating: false, limited: false
  },
  gallery: undefined as GalleryBinding | undefined,
  unsubscribe: undefined as (() => void) | undefined,

  onLoad() {
    this.gallery = new GalleryBinding()
    const capsule = wx.getMenuButtonBoundingClientRect?.()
    if (capsule?.height && capsule.top >= 8) {
      this.setData({ navTop: capsule.top - 8, navHeight: capsule.height + 16 })
    }
    const flow = currentCooking()
    if (!flow) {
      wx.navigateBack()
      return
    }
    if (!flow.editable && !flow.checking && !flow.result && !flow.message && !flow.busy) void flow.recognize()
  },

  onShow() {
    this.setData({ visible: true })
    this.unsubscribe?.()
    this.unsubscribe = currentCooking()?.subscribe(() => this.refresh())
    this.refresh()
  },

  onHide() {
    this.setData({ visible: false })
    this.gallery?.reset()
    this.unsubscribe?.()
  },

  onUnload() { this.gallery?.reset(); this.unsubscribe?.() },

  refresh() {
    const flow = currentCooking()
    if (!flow || !this.data.visible) return
    if (flow.page === 'recipe') {
      this.gallery?.reset()
      this.setData({ visible: false })
      wx.redirectTo({url: '/pages/recipe/index', fail: () => this.setData({visible: true, message: '暂时无法打开今日菜谱，请重试。'})})
      return
    }
    this.gallery?.sync('INGREDIENT', flow.items, token, thumbnails => this.setData({thumbnails}), flow.recognitionId)
    const minDishes = flow.minDishes
    this.setData({items: flow.items, diners: flow.diners, minDishes, maxDishes: minDishes + 1,
      busy: flow.busy, message: flow.message,
      editable: flow.editable, checking: flow.checking, generating: flow.generating, limited: flow.limited},
    () => { if (this.data.visible && !this.data.busy) flow.shown() })
  },

  thumbnailError(event: WechatMiniprogram.BaseEvent) {
    const {name, url} = event.currentTarget.dataset
    if (typeof name !== 'string' || this.data.thumbnails[name] !== url) return
    const thumbnails = {...this.data.thumbnails}
    delete thumbnails[name]
    this.setData({thumbnails})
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

  selectDiners(event: WechatMiniprogram.TouchEvent) {
    currentCooking()?.selectDiners(Number(event.currentTarget.dataset.diners))
  },

  recognize() { void currentCooking()?.recognize() },
  generate() {
    const flow = currentCooking()
    if (flow?.page === 'recipe') this.refresh()
    else void flow?.generate()
  },
  check() { void currentCooking()?.check() },
  back() { wx.navigateBack() },
  reselect() { returnToEntry('请重新选择食材图片。') }
})
