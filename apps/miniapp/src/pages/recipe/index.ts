import { currentCooking } from '../../state/cooking-session'
import { Recipe } from '../../state/cooking'
import { token } from '../../state/active-flow'
import { GalleryBinding } from '../../services/gallery'

Page({
  data: {navTop: 20, navHeight: 44, ingredients: '', pantry: '', seasonings: '',
    cookingSteps: [] as {text: string; seasoningAmounts: string}[],
    dishes: [] as Recipe[], selectedIndex: 0, images: {} as Record<string, string>,
    visible: false, recipe: null as Recipe | null, busy: '', status: '', placeholderDishes: [] as number[],
    saved: false, checking: false, generating: false, canGenerate: false, limited: false},
  gallery: undefined as GalleryBinding | undefined,
  unsubscribe: undefined as (() => void) | undefined,

  onLoad() {
    this.gallery = new GalleryBinding()
    const capsule = wx.getMenuButtonBoundingClientRect?.()
    if (capsule?.height && capsule.top >= 8) {
      this.setData({ navTop: capsule.top - 8, navHeight: capsule.height + 16 })
    }
  },

  onShow() {
    const flow = currentCooking()
    if (!flow) {
      wx.navigateBack()
      return
    }
    this.unsubscribe?.()
    this.unsubscribe = flow.subscribe(() => { if (currentCooking() === flow) this.refresh() })
    this.refresh(true)
  },

  onHide() {
    this.setData({visible: false})
    this.gallery?.reset()
    this.unsubscribe?.()
  },

  onUnload() { this.gallery?.reset(); this.unsubscribe?.() },

  refresh(opening = false) {
    const flow = currentCooking()
    if (!flow || (!opening && !this.data.visible)) return
    if (flow.page === 'confirm') {
      this.gallery?.reset()
      this.setData({visible: false})
      wx.redirectTo({url: '/pages/confirm/index', fail: () => this.setData({visible: true, status: '暂时无法返回确认页。'})})
      return
    }
    const recipe = flow.selectedDish
    const dishes = flow.dishes
    const placeholderDishes = flow.waitingForMenu ? Array.from({length: flow.minDishes}, (_, index) => index) : []
    const isCurrent = () => this.data.visible && currentCooking() === flow
    const ingredients: string[] = []
    const pantry: string[] = []
    const seasonings: string[] = []
    const seasoningAmounts = new Map<string, string>()
    for (const item of recipe?.ingredients ?? []) {
      if (item.role === 'SEASONING') {
        seasonings.push(item.name)
        if (item.amount) seasoningAmounts.set(item.key, item.name + ' ' + item.amount)
        continue
      }
      const group = item.bring ? pantry : ingredients
      group.push(item.amount ? item.name + ' ' + item.amount : item.name)
    }
    const cookingSteps = (recipe?.steps ?? []).map(step => {
      const amounts: string[] = []
      for (const key of step.ingredientKeys ?? []) {
        const amount = seasoningAmounts.get(key)
        if (amount) {
          amounts.push(amount)
          seasoningAmounts.delete(key)
        }
      }
      return {text: step.text, seasoningAmounts: amounts.join('、')}
    })
    this.setData({visible: true, recipe: recipe ?? null, dishes, placeholderDishes, selectedIndex: flow.selectedIndex,
      ingredients: ingredients.join('、'), pantry: pantry.join('、'), seasonings: seasonings.join('、'), cookingSteps,
      busy: flow.busy, status: flow.recipeStatus,
      saved: flow.saved, checking: flow.checking, generating: flow.generating, canGenerate: flow.canGenerate, limited: flow.limited},
    () => { if (isCurrent() && !this.data.busy) flow.shown() })
    this.gallery?.sync('RECIPE', dishes.map(dish => dish.name), token, images => {
      if (isCurrent()) this.setData({images})
    },
      recipe ? flow.result?.resultId : undefined)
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
  retry() { void currentCooking()?.generate() },
  save() { void currentCooking()?.save() },
  edit() {
    const flow = currentCooking()
    if (flow && !flow.busy && (!flow.checking || !flow.selectedDish)) flow.recover()
  },
  check() { void currentCooking()?.check() }
})
