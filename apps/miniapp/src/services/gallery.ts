import { acquireGalleryPhoto, galleryFileUrls, GalleryTask } from './cloudbase-business'
import { request } from './flow-api'

type Kind = 'INGREDIENT' | 'RECIPE'
type Hit = {name: string; fileId: string}
type Images = Record<string, string>
type LookupResponse = {items: Hit[]; tasks?: GalleryTask[]}
const pendingPhotos = new Map<string, Promise<string | undefined>>()
const queuedPhotos: (() => void)[] = []
const MAX_PHOTO_REQUESTS = 3
let activePhotos = 0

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

async function enrich(token: string, task: GalleryTask): Promise<string | undefined> {
  const receipt = await acquireGalleryPhoto(task)
  if (!receipt) return
  const {items} = await request<LookupResponse>(token, 'POST', '/gallery/lookup', {
    kind: task.kind, names: [task.name], receipts: [{name: task.name, receipt}]
  }, undefined, 6000)
  return (await resolveImages(items, [task.name]))[task.name]
}

function acquireOnce(token: string, task: GalleryTask): Promise<string | undefined> {
  const existing = pendingPhotos.get(task.key)
  if (existing) return existing
  const pending = new Promise<string | undefined>((resolve, reject) => {
    const start = () => {
      activePhotos++
      const request = task.expires * 1000 <= Date.now() ? Promise.resolve(undefined) : enrich(token, task)
      void request.then(resolve, reject).finally(() => {
        activePhotos--
        queuedPhotos.shift()?.()
      })
    }
    if (activePhotos < MAX_PHOTO_REQUESTS) start()
    else queuedPhotos.push(start)
  }).finally(() => pendingPhotos.delete(task.key))
  pendingPhotos.set(task.key, pending)
  return pending
}

async function lookup(token: string, kind: Kind, names: string[], sourceId?: string,
                      showUpdate?: (images: Images) => void): Promise<Images> {
  const source = sourceId && (kind === 'RECIPE' ? {resultId: sourceId} : {recognitionId: sourceId})
  const {items, tasks} = await request<LookupResponse>(token, 'POST', '/gallery/lookup',
    {kind, names, ...(source || {})}, undefined, 6000)
  const published = resolveImages(items, names)
  for (const task of tasks ?? []) {
    const displayName = task.lookupName ?? task.name
    if (sourceId && task.kind === kind && names.includes(displayName)) {
      void acquireOnce(token, task).then(url => {
        if (url) showUpdate?.({[displayName]: url})
      }).catch(() => undefined)
    }
  }
  return published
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
       show: (images: Images) => void, sourceId?: string) {
    const names = Array.from(new Set(source))
    const key = JSON.stringify([kind, names, sourceId])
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
    void Promise.resolve().then(() => authorize()).then(token => this.load(token, kind, names, sourceId, update))
      .then(update).catch(() => undefined)
  }
}
