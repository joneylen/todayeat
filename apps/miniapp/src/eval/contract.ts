import { SEASONING_WHITELIST } from './cases'

export type Usage = { prompt_tokens: number; completion_tokens: number; total_tokens: number }
export type RecipeIngredient = { key: string; name: string; role: string; amount: string; bring: boolean }
export type Recipe = { name: string; ingredients: RecipeIngredient[]; steps: { text: string; ingredientKeys: string[] }[] }

const AMOUNT = /^[0-9０-９一二三四五六七八九十半./–— -]*(?:个|克|千克|毫升|升|份|勺|茶匙|汤匙|撮|片|根|颗|段|块|适量)$/

export function extractJson(text: string): unknown {
  const trimmed = text.trim().replace(/^```(?:json)?\s*/i, '').replace(/\s*```$/, '')
  const start = trimmed.indexOf('{')
  const end = trimmed.lastIndexOf('}')
  if (start < 0 || end <= start) throw new Error('SCHEMA')
  return JSON.parse(trimmed.slice(start, end + 1))
}

export function normalizeItems(values: unknown, allowEmpty: boolean): string[] {
  if (!Array.isArray(values)) throw new Error('SCHEMA')
  const result: string[] = []
  for (const value of values) {
    if (typeof value !== 'string') throw new Error('SCHEMA')
    const text = value.trim()
    if (!text || Array.from(text).length > 20 || !/[\p{L}\p{N}]/u.test(text) || /[\u0000-\u001f\u007f]/u.test(text)) {
      throw new Error('SCHEMA')
    }
    if (!result.includes(text)) result.push(text)
  }
  if (result.length > 20 || (!allowEmpty && result.length === 0)) throw new Error('SCHEMA')
  return result
}

export function parseRecognition(text: string): string[] {
  const node = extractJson(text) as { items?: unknown }
  if (!node || typeof node !== 'object') throw new Error('SCHEMA')
  return normalizeItems(node.items, true)
}

export function parseRecipe(text: string, items: string[]): Recipe {
  const node = extractJson(text) as Recipe
  if (!node || typeof node !== 'object' || typeof node.name !== 'string' || !node.name.trim() ||
      Array.from(node.name.trim()).length > 64) throw new Error('SCHEMA')
  if (!Array.isArray(node.ingredients) || node.ingredients.length === 0 || node.ingredients.length > 32) {
    throw new Error('SCHEMA')
  }
  if (!Array.isArray(node.steps) || node.steps.length === 0 || node.steps.length > 32) throw new Error('SCHEMA')
  const available = new Set(items)
  const keys = new Set<string>()
  const names = new Set<string>()
  const ingredients: RecipeIngredient[] = []
  for (const raw of node.ingredients) {
    if (!raw || typeof raw.key !== 'string' || typeof raw.name !== 'string' || typeof raw.role !== 'string' ||
        typeof raw.amount !== 'string' || typeof raw.bring !== 'boolean') throw new Error('SCHEMA')
    const key = raw.key.trim()
    const name = raw.name.trim()
    const amount = raw.amount.trim()
    if (!key || Array.from(key).length > 32 || !name || Array.from(name).length > 20 ||
        !amount || Array.from(amount).length > 24 || !AMOUNT.test(amount)) throw new Error('SCHEMA')
    const main = raw.role === 'MAIN'
    if (main ? !available.has(name) : raw.role !== 'SEASONING' || !SEASONING_WHITELIST.includes(name)) {
      throw new Error('ELIGIBILITY')
    }
    if (keys.has(key) || names.has(name)) throw new Error('SCHEMA')
    keys.add(key)
    names.add(name)
    ingredients.push({ key, name, role: raw.role, amount, bring: !main && !available.has(name) })
  }
  if (!ingredients.some(item => item.role === 'MAIN')) throw new Error('ELIGIBILITY')
  const used = new Set<string>()
  const steps = node.steps.map(raw => {
    if (!raw || typeof raw.text !== 'string' || !raw.text.trim() || !Array.isArray(raw.ingredientKeys)) {
      throw new Error('SCHEMA')
    }
    const ingredientKeys: string[] = []
    for (const key of raw.ingredientKeys) {
      if (typeof key !== 'string' || !keys.has(key) || ingredientKeys.includes(key)) throw new Error('STEP_CLOSURE')
      ingredientKeys.push(key)
      used.add(key)
    }
    return { text: raw.text.trim(), ingredientKeys }
  })
  if (used.size !== keys.size) throw new Error('STEP_CLOSURE')
  return { name: node.name.trim(), ingredients, steps }
}

export function scoreRecognition(labels: string[], predicted: string[]) {
  const expected = new Set(labels)
  const actual = new Set(predicted)
  const missed = labels.filter(item => !actual.has(item))
  const extra = predicted.filter(item => !expected.has(item))
  return {
    missed,
    extra,
    hit: labels.filter(item => actual.has(item)).length,
    labelCount: labels.length,
    predictedCount: predicted.length
  }
}

export function readUsage(value: unknown): Usage | undefined {
  if (!value || typeof value !== 'object') return undefined
  const usage = value as Record<string, unknown>
  const prompt = Number(usage.prompt_tokens)
  const completion = Number(usage.completion_tokens)
  const total = Number(usage.total_tokens)
  if (![prompt, completion, total].every(Number.isFinite)) return undefined
  return { prompt_tokens: prompt, completion_tokens: completion, total_tokens: total }
}

export function readModelText(response: unknown): { text: string; usage?: Usage } {
  if (typeof response === 'string') return { text: response }
  if (!response || typeof response !== 'object') throw new Error('EMPTY')
  const body = response as {
    text?: unknown
    usage?: unknown
    choices?: { message?: { content?: unknown } }[]
  }
  const content = body.choices?.[0]?.message?.content
  const text = typeof content === 'string' ? content : typeof body.text === 'string' ? body.text : ''
  if (!text.trim()) throw new Error('EMPTY')
  return { text, usage: readUsage(body.usage) }
}
