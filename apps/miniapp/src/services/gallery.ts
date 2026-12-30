import { galleryFileUrls } from './cloudbase-business'
import { request } from './flow-api'

type Kind = 'INGREDIENT' | 'RECIPE'
type Hit = {name: string; fileId: string}
type Images = Record<string, string>

async function lookup(token: string, kind: Kind, names: string[]): Promise<Images> {
  const {items} = await request<{items: Hit[]}>(token, 'POST', '/gallery/lookup', {kind, names}, undefined, 6000)
  if (!items.length) return {}
  const urls = await galleryFileUrls(items.map(item => item.fileId))
  const images: Images = Object.create(null)
  for (const item of items) {
    const url = urls.get(item.fileId)
    if (url && names.includes(item.name)) images[item.name] = url
  }
  return images
}

export class GalleryBinding {
  private key = ''
  private revision = 0

  constructor(private readonly load = lookup) {}

  reset() {
    this.key = ''
    this.revision++
  }

  sync(kind: Kind, source: readonly string[], authorize: ((refresh?: boolean) => Promise<string>) | undefined,
       show: (images: Images) => void) {
    const names = Array.from(new Set(source))
    const key = JSON.stringify([kind, names])
    if (this.key === key) return
    this.key = key
    const revision = ++this.revision
    show({})
    if (!names.length || !authorize) return
    void Promise.resolve().then(() => authorize()).then(token => this.load(token, kind, names))
      .then(images => { if (revision === this.revision) show(images) }).catch(() => undefined)
  }
}
