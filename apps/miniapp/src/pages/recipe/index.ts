import { currentCooking } from '../../state/cooking-session'
import { Recipe } from '../../state/cooking'
import { token } from '../../state/active-flow'
import { GalleryBinding } from '../../services/gallery'

Page({
  data: {navTop: 20, navHeight: 44, ingredients: '', pantry: '',
    dishes: [] as Recipe[], selectedIndex: 0, images: {} as Record<string, string>,
    visible: false, recipe: undefined as Recipe | undefined, busy: '', message: '',
    saved: false, checking: false, limited: false},
  gallery: undefined as GalleryBinding | undefined,

  onLoad() {
    this.gallery = new GalleryBinding()
    const capsule = wx.getMenuButtonBoundingClientRect?.()
    if (capsule?.height && capsule.top >= 8) {
      this.setData({ navTop: capsule.top - 8, navHeight: capsule.height + 16 })
    }
  },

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
    this.gallery?.reset()
    currentCooking()?.subscribe()
  },

  onUnload() { this.gallery?.reset(); currentCooking()?.subscribe() },

  refresh() {
    const flow = currentCooking()
    if (!flow || !this.data.visible) return
    if (flow.page === 'confirm') {
      this.gallery?.reset()
      this.setData({visible: false})
      wx.redirectTo({url: '/pages/confirm/index', fail: () => this.setData({visible: true, message: '暂时无法返回确认页。'})})
      return
    }
    const recipe = flow.selectedDish
    this.gallery?.sync('RECIPE', flow.dishes.map(dish => dish.name), token, images => this.setData({images}),
      flow.result?.resultId)
    const ingredients: string[] = []
    const pantry: string[] = []
    for (const item of recipe?.ingredients ?? []) {
      const group = item.bring ? pantry : ingredients
      group.push(item.amount ? item.name + ' ' + item.amount : item.name)
    }
    this.setData({recipe, dishes: flow.dishes, selectedIndex: flow.selectedIndex,
      ingredients: ingredients.join('、'), pantry: pantry.join('、'),
      busy: flow.busy, message: flow.message,
      saved: flow.saved, checking: flow.checking, limited: flow.limited},
    () => { if (this.data.visible && !this.data.busy) flow.shown() })
  },

  dishImageError(event: WechatMiniprogram.BaseEvent) {
    const {name, url} = event.currentTarget.dataset
    if (typeof name !== 'string' || this.data.images[name] !== url) return
    const images = {...this.data.images}
    delete images[name]
    this.setData({images})
  },

  selectDish(event: WechatMiniprogram.TouchEvent) {
    currentCooking()?.selectDish(Number(event.currentTarget.dataset.index))
  },
  replace() { void currentCooking()?.replace() },
  refreshMenu() { void currentCooking()?.refreshMenu() },
  save() { void currentCooking()?.save() },
  edit() {
    const flow = currentCooking()
    if (flow && !flow.busy && !flow.checking) flow.recover()
  },
  check() { void currentCooking()?.check() }
})
