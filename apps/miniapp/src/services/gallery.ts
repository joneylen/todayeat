import { acquireGalleryPhoto, galleryFileUrls, GalleryTask } from './cloudbase-business'
import { request } from './flow-api'

type Kind = 'INGREDIENT' | 'RECIPE'
type Hit = {name: string; fileId: string}
type Images = Record<string, string>
type LookupResponse = {items: Hit[]; tasks?: GalleryTask[]}

async function resolveImages(items: Hit[], names: string[]): Promise<Images> {
  if (!items.length) return {}
  const urls = await galleryFileUrls(items.map(item => item.fileId))
  const images: Images = Object.create(null)
  for (const item of items) {
    const url = urls.get(item.fileId)
    if (url && names.includes(item.name)) images[item.name] = url
  }
  return images
}

async function enrich(token: string, task: GalleryTask): Promise<Images> {
  const receipt = await acquireGalleryPhoto(task)
  if (!receipt) return {}
  const {items} = await request<LookupResponse>(token, 'POST', '/gallery/lookup', {
    kind: 'RECIPE', names: [task.name], receipts: [{name: task.name, receipt}]
  }, undefined, 6000)
  return resolveImages(items, [task.name])
}

async function lookup(token: string, kind: Kind, names: string[], resultId?: string,
                      showUpdate?: (images: Images) => void): Promise<Images> {
  const {items, tasks} = await request<LookupResponse>(token, 'POST', '/gallery/lookup',
    {kind, names, ...(resultId ? {resultId} : {})}, undefined, 6000)
  for (const task of tasks ?? []) {
    if (kind === 'RECIPE' && resultId && names.includes(task.name)) {
      void enrich(token, task).then(images => showUpdate?.(images)).catch(() => undefined)
    }
  }
  return resolveImages(items, names)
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
       show: (images: Images) => void, resultId?: string) {
    const names = Array.from(new Set(source))
    const key = JSON.stringify([kind, names, resultId])
    if (this.key === key) return
    this.key = key
    const revision = ++this.revision
    let current: Images = {}
    show(current)
    if (!names.length || !authorize) return
    const update = (images: Images) => {
      if (revision !== this.revision || !Object.keys(images).length) return
      current = {...current, ...images}
      show(current)
    }
    void Promise.resolve().then(() => authorize()).then(token => this.load(token, kind, names, resultId, update))
      .then(update).catch(() => undefined)
  }
}
