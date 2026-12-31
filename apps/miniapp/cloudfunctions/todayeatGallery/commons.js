const API = 'https://commons.wikimedia.org/w/api.php'
const DOWNLOAD_HOSTS = ['upload.wikimedia.org', 'thumb.wikimedia.org']
const EXACT_FILES = new Map([['番茄炒蛋', '183835239']])
const RECIPE_NAMES = new Map([
  ['番茄炒蛋', ['番茄炒鸡蛋', '西红柿炒鸡蛋', '西紅柿炒雞蛋', 'Tomato with egg', 'Stir-fried tomato and scrambled eggs']],
  ['麻婆豆腐', ['Mapo doufu', 'Mapo tofu']],
  ['宫保鸡丁', ['宮保雞丁', 'Kung Pao chicken']],
  ['红烧肉', ['紅燒肉', 'Red braised pork belly']],
  ['拍黄瓜', ['拍黃瓜', 'Smashed cucumber salad']]
])
const INGREDIENT_FILES = new Map([['卷心菜', 'File:Green cabbage.jpg']])
const INGREDIENT_NAMES = new Map([
  ['卷心菜', ['包菜', '圆白菜', '捲心菜', 'Green cabbage', 'Cabbage']],
  ['红枣', ['紅棗', 'Dried jujube', 'Dried jujubes', 'Dried red dates']],
  ['柠檬', ['檸檬', 'Lemon', 'Lemons']],
  ['大米', ['白米', 'Raw rice', 'Uncooked rice', 'White rice grains']],
  ['啤酒', ['Beer', 'Glass of beer']],
  ['橙子', ['甜橙', 'Sweet orange', 'Orange fruit']],
  ['香菇', ['Shiitake', 'Shiitake mushrooms']],
  ['小米', ['Foxtail millet grains', 'Foxtail millet seeds']],
  ['西葫芦', ['西葫蘆', '角瓜', 'Zucchini', 'Courgette']]
])

function label(value = '') {
  return String(value).normalize('NFKC').toLowerCase().replace(/\s+/g, ' ').trim()
}

function photo(page, labels, ingredient) {
  const image = page?.imageinfo?.[0]
  if (!Number.isSafeInteger(page?.pageid) || page.pageid < 1 || !image
      || !['image/jpeg', 'image/png'].includes(image.mime)) return undefined
  const metadata = image.extmetadata || {}
  const license = metadata.LicenseUrl?.value || ''
  if (!/^https?:\/\/creativecommons\.org\/publicdomain\/zero\/1\.0(?:\/deed\.[a-z-]+)?\/?$/i.test(license)) {
    return undefined
  }

  const title = String(page.title).replace(/^File:/i, '').replace(/\.(?:jpe?g|png)$/i, '')
  const categories = ingredient ? [] : String(metadata.Categories?.value || '').split('|')
  const matches = [title, metadata.ObjectName?.value, ...categories].some(value => labels.has(label(value)))
  if (!matches) return undefined

  const url = new URL(image.thumburl || image.url)
  if (url.protocol !== 'https:' || !DOWNLOAD_HOSTS.includes(url.hostname) || url.username || url.password || url.port) return undefined
  return {url: url.href, requestId: `commons:${page.pageid}`}
}

async function findCommons(name, {query, download, format, kind}) {
  const ingredient = kind === 'INGREDIENT'
  const names = ingredient ? INGREDIENT_NAMES : RECIPE_NAMES
  const canonical = [...names].find(([key, aliases]) => key === name || aliases.includes(name))?.[0] || name
  const translations = names.get(canonical) || []
  const labels = new Set([canonical, ...translations].map(label))
  const file = (ingredient ? INGREDIENT_FILES : EXACT_FILES).get(canonical)
  const searchNames = [canonical, translations.find(term => /^[a-z]/i.test(term))].filter(Boolean)
  const searches = searchNames.map(term => ({generator: 'search', gsrnamespace: '6', gsrlimit: '10',
    gsrsearch: `intitle:"${term}"`}))
  if (file) searches.unshift(ingredient ? {titles: file} : {pageids: file})
  let downloads = 0
  for (const search of searches) {
    const url = new URL(API)
    url.search = new URLSearchParams({action: 'query', prop: 'imageinfo', iiprop: 'url|mime|extmetadata',
      iiurlwidth: '960', format: 'json', formatversion: '2', ...search}).toString()
    const payload = await query(url.href).catch(() => undefined)
    const pages = Array.isArray(payload?.query?.pages) ? payload.query.pages : []
    for (const page of pages) {
      try {
        const candidate = photo(page, labels, ingredient)
        if (!candidate) continue
        if (++downloads > 2) return undefined
        const bytes = await download(candidate.url, DOWNLOAD_HOSTS)
        if (format(bytes)) return {bytes, requestId: candidate.requestId}
      } catch {
        // A broken file can be skipped while looking for a usable match.
      }
    }
  }
}

module.exports = {findCommons}
