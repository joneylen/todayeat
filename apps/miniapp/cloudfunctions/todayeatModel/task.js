const crypto = require('node:crypto')

const MODELS = Object.freeze({
  RECOGNIZE: 'hy4-flash',
  GENERATE: 'deepseek-v4.1-flash',
  RETRY: 'deepseek-v4.1-flash',
  REPLACE: 'deepseek-v4.1-flash'
})
const APP_ID = 'wx3d07daa33a436854'
const KINDS = new Set(Object.keys(MODELS))

function modelFor(kind) {
  return Object.prototype.hasOwnProperty.call(MODELS, kind) ? MODELS[kind] : null
}

function hmac(secret, canonical) {
  return crypto.createHmac('sha256', secret).update(canonical, 'utf8').digest('hex')
}

function sha256Hex(bytes) {
  return crypto.createHash('sha256').update(bytes).digest('hex')
}

function same(left, right) {
  if (typeof left !== 'string' || typeof right !== 'string') return false
  const a = Buffer.from(left)
  const b = Buffer.from(right)
  return a.length === b.length && crypto.timingSafeEqual(a, b)
}

function ticketCanonical(task) {
  return ['todayeat-task-v1', task.taskId, task.operationId, task.attemptId, task.kind, task.model,
    task.inputDigest, String(task.expiresAt), task.appId].join('\n')
}

function resultCanonical(result) {
  return ['todayeat-result-v1', result.taskId, result.operationId, result.kind, result.model, result.inputDigest,
    result.outputDigest, result.failure || '', String(result.expiresAt)].join('\n')
}

function verifyTicket(secret, task, now) {
  if (!task || typeof task !== 'object') return 'INVALID_TASK'
  if (!KINDS.has(task.kind) || task.model !== modelFor(task.kind) || task.appId !== APP_ID) return 'INVALID_TASK'
  if (!Number.isFinite(task.expiresAt) || now >= task.expiresAt) return 'TIMEOUT'
  const expected = hmac(secret, ticketCanonical(task))
  return same(task.signature, expected) ? '' : 'BAD_SIGNATURE'
}

function recognitionPrompt() {
  return '只识别图片中可见的可食用食材。只输出 JSON：{"items":["食材名"]}。不要猜测未见食材，不要输出解释。无食材时 items 为空数组。每项不超过 20 字。'
}

const RECIPE_EXAMPLE = '{"name":"炒鸡蛋","method":"FRY","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"}],"steps":[{"action":"BEAT","ingredientKeys":["egg"]},{"action":"SCRAMBLE","ingredientKeys":["egg"],"heat":"MEDIUM","seconds":45,"until":"SET"},{"action":"SERVE","ingredientKeys":["egg"]}]}'

const COMMON_DISHES = [
  ['番茄炒蛋', '番茄', '鸡蛋'], ['番茄蛋花汤', '番茄', '鸡蛋'], ['青椒肉丝', '青椒', '猪瘦肉'],
  ['尖椒炒肉', '尖椒', '猪肉'], ['肉末豆腐', '猪肉', '豆腐'], ['青椒土豆丝', '青椒', '土豆'],
  ['鸡蛋炒饭', '鸡蛋', '米饭'], ['黄瓜炒蛋', '黄瓜', '鸡蛋'], ['西葫芦炒蛋', '西葫芦', '鸡蛋'],
  ['莲藕排骨汤', '莲藕', '排骨'], ['土豆炖牛肉', '土豆', '牛肉'], ['香菇炒鸡丁', '香菇', '鸡胸肉'],
  ['蒜蓉空心菜', '大蒜', '空心菜'], ['冬瓜虾仁汤', '冬瓜', '虾仁'], ['小葱拌豆腐', '小葱', '豆腐'],
  ['酸辣土豆丝', '土豆'], ['醋溜白菜', '大白菜'], ['清炒娃娃菜', '娃娃菜'], ['虎皮尖椒', '尖椒'],
  ['清炒上海青', '上海青'], ['清炒青菜', '青菜'], ['清炒西兰花', '西兰花'], ['清炒包菜', '包菜'],
  ['拍黄瓜', '黄瓜'], ['蒸水蛋', '鸡蛋'], ['炒鸡蛋', '鸡蛋'], ['红烧茄子', '茄子'],
  ['家常煎豆腐', '豆腐'], ['红烧肉', '五花肉'], ['清蒸鲈鱼', '鲈鱼'], ['清炒冬瓜', '冬瓜']
]
const COMMON_ITEM_ALIASES = new Map([
  ['西红柿', '番茄'], ['洋柿子', '番茄'], ['马铃薯', '土豆'], ['荷兰薯', '土豆'],
  ['角瓜', '西葫芦'], ['蒜', '大蒜'], ['蒜头', '大蒜'], ['卷心菜', '包菜'], ['圆白菜', '包菜']
])

function commonDishMatches(items) {
  const available = new Set(items.map(item => COMMON_ITEM_ALIASES.get(item) || item))
  return COMMON_DISHES.filter(([, ...mains]) => mains.every(main => available.has(main)))
}

function dishPreference(items, excluded = [], previous = []) {
  const matches = commonDishMatches(items).filter(([name]) => !excluded.includes(name))
  const ordered = matches.filter(([name]) => !previous.includes(name))
    .concat(matches.filter(([name]) => previous.includes(name)))
  const candidates = ordered.slice(0, 12).map(([name, ...mains]) => `${name}（${mains.join('、')}）`).join('、')
  return [
    '选菜优先级：先选主料齐全的经典家常菜，其次选择其他熟悉且主料相配的家常菜，候选不足才用自由搭配补足道数。',
    candidates ? `符合清单的优先候选：${candidates}。先从这些候选选，候选用标准菜名和括号内的经典主料。` : '',
    '允许剩余食材留到下餐。自由搭配用常见做法，优先单料菜；避免为消耗食材或凑菜数拼出罕见组合。换菜应优先补一道未在同桌出现的菜。'
  ].join('')
}

function prioritizeCommonDishes(output, items) {
  if (!Array.isArray(output?.dishes) || !Array.isArray(items)) return output
  const known = new Set(commonDishMatches(items).map(([name]) => name))
  const priority = dish => Number(known.has(dish?.name))
  return {...output, dishes: [...output.dishes].sort((a, b) => priority(b) - priority(a))}
}

function recipeRules() {
  return [
    '菜品的 method 只能是 SIMMER、STEAM、FRY、MIX、PREPARE。',
    '非主料（role=SEASONING）只能是盐、食用油、酱油、生抽、老抽、醋、料酒、白糖、淀粉、胡椒粉、花椒、辣椒粉、清水。',
    'amount 必须带常见单位（如 个、颗、片、根、段、块、克、毫升、碗、勺、份、瓣、把）或用 适量、少许，不要写说明文字。',
    '每道菜按实际操作顺序写 3–5 步，拆开备料、下锅和适用的调味或出锅；不要用重复动作凑步数。',
    '每步只用 action 和本步涉及的 ingredientKeys，以及适用的 heat、seconds、until。所有配料都要在步骤中至少引用一次，不得引用未列 key，不要写 text。',
    'action 选一项：PREPARE备料、RINSE洗净沥干、SLICE切薄片、DICE切小丁、SHRED切细丝、CUT切块、BEAT打散、MIX拌匀、MARINATE腌制、HEAT_OIL热油、ADD下料、STIR_FRY翻炒、PAN_FRY煎、FLIP翻面续煎、SCRAMBLE推炒蛋液、BOIL煮、BLANCH焯烫、SIMMER续煮、STEAM加盖蒸、SEASON调味拌匀、REMOVE盛出备用、SERVE装盘。',
    '烹调时尽量给出 heat（LOW小火、MEDIUM中火、HIGH大火）和预计 seconds（1–7200 的整数），有可观察状态时给出 until：HOT表面微微流动（热油）、BOILING持续冒泡、SET凝固无流动液体、GOLDEN表面金黄、AROMATIC出香、SOFTENED变软、TENDER筷子可扎透、THICKENED汤汁变稠、REDUCED汤汁收少、COOKED_THROUGH完全熟透。省略不适用的字段。'
  ].join('')
}

function recipePrompt(context) {
  if (Array.isArray(context)) {
    return [
      '根据给定食材生成一道菜，只输出 JSON，不要解释。',
      '主料（role=MAIN）必须来自最终清单。',
      `结构示例：${RECIPE_EXAMPLE}。`,
      dishPreference(context),
      recipeRules(),
      `最终清单：${context.join('、')}`
    ].join('')
  }
  const items = Array.isArray(context?.items) ? context.items.map(String) : []
  const diners = Number.isInteger(context?.diners) ? context.diners : 2
  const min = Number.isInteger(context?.minDishes) ? context.minDishes : Math.min(diners + 1, 6)
  const max = Number.isInteger(context?.maxDishes) ? context.maxDishes : Math.min(diners + 2, 7)
  const structure = `结构示例：{"dishes":[${RECIPE_EXAMPLE}]}。`
  if (context?.mode === 'REPLACE') {
    const current = context?.replaceDish?.name || ''
    const others = Array.isArray(context?.otherDishNames) ? context.otherDishNames.map(String) : []
    return [
      '根据给定食材为当前选中的菜换一道新的常见家常菜，只输出 JSON，不要解释。',
      `当前要替换的菜：${current}。桌上其它菜：${others.join('、') || '无'}；新菜应尽量与其它菜不重复。`,
      structure,
      '必须且只能输出 1 道菜；每道菜只使用最终清单中相配的 1~3 种主料，不把不相关食材硬凑成一盘；食材不够时可增加少量 "bring":true 的需自备常见配料，但至少保留 1 种清单内主料。',
      dishPreference(items, [current, ...others]),
      recipeRules(),
      `最终清单：${items.join('、')}`
    ].join('')
  }
  const previous = Array.isArray(context?.previousDishNames) ? context.previousDishNames.map(String) : []
  const refresh = context?.mode === 'MENU_REFRESH'
  return [
    refresh ? '根据给定食材和用餐人数重新搭配一整桌常见家常菜，只输出 JSON，不要解释。' : '根据给定食材和用餐人数生成多道常见家常菜，只输出 JSON，不要解释。',
    `用餐人数：${diners} 人；本餐必须生成 ${min} 到 ${max} 道菜（含边界）。`,
    structure,
    '每道菜只使用最终清单中相配的 1~3 种主料，不把不相关食材硬凑成一盘；优先常见家常搭配，菜名与步骤必须对应。',
    '食材不够时可增加少量 "bring":true 的需自备常见配料，但每道菜至少保留 1 种清单内主料；菜数仍必须在 ' + min + ' 到 ' + max + ' 道之间。',
    refresh && previous.length ? `上一批菜：${previous.join('、')}；请换一批不同搭配，不要原样重复。` : '',
    dishPreference(items, [], refresh ? previous : []),
    recipeRules(),
    `最终清单：${items.join('、')}`
  ].join('')
}

function extractJson(text) {
  const trimmed = String(text || '').trim().replace(/^```(?:json)?\s*/i, '').replace(/\s*```$/, '')
  const start = trimmed.indexOf('{')
  const end = trimmed.lastIndexOf('}')
  if (start < 0 || end <= start) throw new Error('SCHEMA')
  return JSON.parse(trimmed.slice(start, end + 1))
}

function readModelText(response) {
  if (typeof response === 'string') return response
  if (!response || typeof response !== 'object') throw new Error('EMPTY')
  const content = response.choices && response.choices[0] && response.choices[0].message
    ? response.choices[0].message.content : undefined
  const text = typeof content === 'string' ? content : typeof response.text === 'string' ? response.text : ''
  if (!text.trim()) throw new Error('EMPTY')
  return text
}

function itemsDigest(items) {
  return sha256Hex(Buffer.from(items.join('\u001f'), 'utf8'))
}

function canonical(value) {
  if (value === null || value === undefined) return 'null'
  if (Array.isArray(value)) return '[' + value.map(canonical).join(',') + ']'
  if (typeof value === 'object') {
    return '{' + Object.keys(value).sort().map(key => JSON.stringify(key) + ':' + canonical(value[key])).join(',') + '}'
  }
  if (typeof value === 'string') return JSON.stringify(value)
  if (typeof value === 'boolean') return value ? 'true' : 'false'
  if (typeof value === 'number' && Number.isFinite(value)) return String(value)
  return 'null'
}

function signResult(secret, task, output, failure) {
  const outputDigest = output == null ? sha256Hex(Buffer.alloc(0)) : sha256Hex(Buffer.from(canonical(output), 'utf8'))
  const result = {
    taskId: task.taskId,
    operationId: task.operationId,
    kind: task.kind,
    model: task.model,
    inputDigest: task.inputDigest,
    output: output == null ? null : output,
    failure: failure || '',
    outputDigest,
    expiresAt: task.expiresAt
  }
  result.signature = hmac(secret, resultCanonical(result))
  return result
}

module.exports = {
  MODELS, APP_ID, modelFor, hmac, sha256Hex, same, verifyTicket, recognitionPrompt, recipePrompt,
  extractJson, readModelText, itemsDigest, signResult, ticketCanonical, resultCanonical, canonical, prioritizeCommonDishes
}
