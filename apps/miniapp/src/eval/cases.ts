export type PhotoCase = {
  id: string
  file: string
  title: string
  labels: string[]
  category: 'normal' | 'miss' | 'false' | 'empty'
  notes: string
}

export type IngredientCase = {
  id: string
  items: string[]
  notes: string
}

export const PHOTO_CASES: PhotoCase[] = [
  { id: 'IMG-01', file: '/eval-fixtures/photos/img-01-eggs.jpg', title: '煎蛋', labels: ['鸡蛋'], category: 'normal', notes: '锅中煎蛋，标签按可见主料鸡蛋计。Wikimedia Commons Huevo_frito.jpg。' },
  { id: 'IMG-02', file: '/eval-fixtures/photos/img-02-tomato.jpg', title: '番茄', labels: ['番茄'], category: 'normal', notes: '单一主料。别名西红柿记为漏识别，不自动等同。Wikimedia Commons Tomato_je.jpg。' },
  { id: 'IMG-03', file: '/eval-fixtures/photos/img-03-pepper.jpg', title: '三色甜椒', labels: ['青椒', '红椒', '黄椒'], category: 'normal', notes: '同时可见青、红、黄甜椒。Wikimedia Commons Green-Yellow-Red-Pepper-2009.jpg。' },
  { id: 'IMG-04', file: '/eval-fixtures/photos/img-04-potato.jpg', title: '土豆', labels: ['土豆'], category: 'normal', notes: '多色土豆堆，标签按土豆计。Wikimedia Commons Patates.jpg。' },
  { id: 'IMG-05', file: '/eval-fixtures/photos/img-05-carrot.jpg', title: '胡萝卜', labels: ['胡萝卜'], category: 'normal', notes: '带叶胡萝卜，叶不计入必中项。Wikimedia Commons Vegetable-Carrot-Bundle-wStalks.jpg。' },
  { id: 'IMG-06', file: '/eval-fixtures/photos/img-06-onion.jpg', title: '洋葱', labels: ['洋葱'], category: 'normal', notes: '含红皮、黄皮、白皮及切片洋葱，标签按洋葱计。Wikimedia Commons Mixed_onions.jpg。' },
  { id: 'IMG-07', file: '/eval-fixtures/photos/img-07-tofu.jpg', title: '豆腐', labels: ['豆腐'], category: 'normal', notes: '盘中豆腐。Wikimedia Commons Japanese_SilkyTofu_(Kinugoshi_Tofu).JPG。' },
  { id: 'IMG-08', file: '/eval-fixtures/photos/img-08-cabbage.jpg', title: '卷心菜', labels: ['卷心菜'], category: 'normal', notes: '整颗与切开的卷心菜。别名包菜、圆白菜记为漏识别。Wikimedia Commons Cabbage_and_cross_section_on_white.jpg。' },
  { id: 'IMG-09', file: '/eval-fixtures/photos/img-09-cucumber.jpg', title: '黄瓜', labels: ['黄瓜'], category: 'miss', notes: '藤蔓上的黄瓜，叶和花不计入必中项，用于观察漏识别。Wikimedia Commons ARS_cucumber.jpg。' },
  { id: 'IMG-10', file: '/eval-fixtures/photos/img-10-eggplant.jpg', title: '茄子', labels: ['茄子'], category: 'false', notes: '植株上的紫茄子，用于观察误识别。Wikimedia Commons Solanum_melongena_24_08_2012_(1).JPG。' }
]

export const INGREDIENT_CASES: IngredientCase[] = [
  { id: 'CASE-R01', items: ['鸡蛋'], notes: '单食材菜谱对照。' },
  { id: 'CASE-R02', items: ['番茄', '鸡蛋'], notes: '双食材菜谱对照。' },
  { id: 'CASE-R03', items: ['青椒', '土豆'], notes: '双食材菜谱对照。' },
  { id: 'CASE-R04', items: ['胡萝卜', '洋葱', '土豆'], notes: '三食材菜谱对照。' },
  { id: 'CASE-R05', items: ['豆腐', '卷心菜'], notes: '双食材菜谱对照。' }
]

export const SEASONING_WHITELIST = ['盐', '食用油', '酱油', '生抽', '老抽', '醋', '料酒', '白糖', '淀粉', '胡椒粉', '花椒', '辣椒粉', '清水']
