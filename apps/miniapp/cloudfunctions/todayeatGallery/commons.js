const API = 'https://commons.wikimedia.org/w/api.php'
const DOWNLOAD_HOST = 'upload.wikimedia.org'
const NAMES = new Map([
  ['番茄炒蛋', ['番茄炒鸡蛋', '西红柿炒鸡蛋', '西紅柿炒雞蛋', 'Tomato with egg', 'Stir-fried tomato and scrambled eggs']],
  ['麻婆豆腐', ['Mapo doufu', 'Mapo tofu']],
  ['宫保鸡丁', ['宮保雞丁', 'Kung Pao chicken']],
  ['红烧肉', ['紅燒肉', 'Red braised pork belly']],
  ['拍黄瓜', ['拍黃瓜', 'Smashed cucumber salad']]
])

function label(value = '') {
  return String(value).normalize('NFKC').toLowerCase().replace(/\s+/g, ' ').trim()
}

function photo(page, labels) {
  const image = page?.imageinfo?.[0]
  if (!Number.isSafeInteger(page?.pageid) || page.pageid < 1 || !image
      || !['image/jpeg', 'image/png'].includes(image.mime)) return undefined
  const metadata = image.extmetadata || {}
  const license = metadata.LicenseUrl?.value || ''
  if (!/^https?:\/\/creativecommons\.org\/publicdomain\/zero\/1\.0\/?$/i.test(license)) return undefined

  const title = String(page.title).replace(/^File:/i, '').replace(/\.(?:jpe?g|png)$/i, '')
  const categories = String(metadata.Categories?.value || '').split('|')
  const matches = [title, metadata.ObjectName?.value, ...categories].some(value => labels.has(label(value)))
  if (!matches) return undefined

  const url = new URL(image.thumburl || image.url)
  if (url.protocol !== 'https:' || url.hostname !== DOWNLOAD_HOST || url.username || url.password || url.port) return undefined
  return {url: url.href, requestId: `commons:${page.pageid}`}
}

async function findCommons(name, {query, download, format}) {
  const translations = NAMES.get(name) || []
  const terms = [name, ...translations]
  const labels = new Set(terms.map(label))
  const url = new URL(API)
  url.search = new URLSearchParams({action: 'query', generator: 'search', gsrnamespace: '6', gsrlimit: '15',
    gsrsearch: terms.map(term => `"${term}"`).join(' OR '), prop: 'imageinfo', iiprop: 'url|mime|extmetadata',
    iiurlwidth: '1024', format: 'json', formatversion: '2'}).toString()
  const payload = await query(url.href)
  const pages = Array.isArray(payload?.query?.pages) ? payload.query.pages : []
  let downloads = 0
  for (const page of pages) {
    try {
      const candidate = photo(page, labels)
      if (!candidate) continue
      if (++downloads > 2) break
      const bytes = await download(candidate.url, [DOWNLOAD_HOST])
      if (format(bytes)) return {bytes, requestId: candidate.requestId}
    } catch {
      // A broken file can be skipped while looking for a usable match.
    }
  }
}

module.exports = {findCommons}
