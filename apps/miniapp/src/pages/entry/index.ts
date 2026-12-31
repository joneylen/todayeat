type EntrySession = import('../../state/session').SessionState
let entrySession: EntrySession | undefined
let selectionId: string | undefined
let previousFlowId: string | undefined
const previewPhoto = {
  status: 'ready' as const,
  title: '今天吃啥',
  description: '拍下手边的食材，或从相册选一张。',
  retryLabel: '重试',
  sessionRetry: false
}
const previewSessionError = '暂时无法连接局域网测试会话，请确认手机与电脑在同一网络后重试。'


function previewBuild() {
  try {
    const { localLoginCode } = require('../../services/environment') as typeof import('../../services/environment')
    return Boolean(localLoginCode)
  } catch {
    return false
  }
}

function loadEntrySession(): EntrySession {
  if (!entrySession) {
    const { SessionState } = require('../../state/session') as typeof import('../../state/session')
    const { login } = require('../../services/session-api') as typeof import('../../services/session-api')
    const { wechatLogin } = require('../../services/wechat-login') as typeof import('../../services/wechat-login')
    const { localLoginCode } = require('../../services/environment') as typeof import('../../services/environment')
    entrySession = new SessionState(() => login(wechatLogin), Date.now, Boolean(localLoginCode))
  }
  return entrySession
}

Page({
  data: {
    navTop: 20,
    navHeight: 44,
    status: 'loading' as import('../../state/session').EntryStatus,
    title: '正在登录',
    description: '',
    retryLabel: '重试微信登录',
    imagePath: '',
    choosing: false,
    uploading: false,
    showSettings: false,
    selectionMessage: '',
    sessionRetry: false,
    showEval: false
  },

  onLoad() {
    const capsule = typeof wx === 'undefined' ? undefined : wx.getMenuButtonBoundingClientRect?.()
    if (capsule?.height && capsule.top >= 8) {
      this.setData({ navTop: capsule.top - 8, navHeight: capsule.height + 16 })
    }
    return this.signIn()
  },

  onShow() {
    try {
      const { readGate } = require('../../services/cloudbase-eval') as typeof import('../../services/cloudbase-eval')
      this.setData({ showEval: readGate().allowed })
    } catch {
      this.setData({ showEval: false })
    }
    const { takeEntryNotice } = require('../../state/active-flow') as typeof import('../../state/active-flow')
    const notice = takeEntryNotice()
    if (notice) {
      selectionId = undefined
      this.setData({ imagePath: '', selectionMessage: notice })
      if (notice === '仅向受邀账户开放。') {
        entrySession?.invalidate()
        this.setData({status: 'denied', title: '暂未获得内测资格', description: notice})
        return
      }
    }
    if (previewBuild()) {
      if (this.data.status !== 'ready') this.setData(previewPhoto)
      if (!entrySession?.active()) void this.signIn()
      return
    }
    if (entrySession?.current().status === 'ready' && !entrySession.active()) {
      this.setData({ imagePath: '', showSettings: false, selectionMessage: '' })
      void this.signIn()
    }
  },

  async signIn() {
    const preview = previewBuild()
    try {
      if (preview) this.setData(previewPhoto)
      const session = loadEntrySession()
      const result = session.login()
      if (!preview) this.setData(session.current())
      const state = await result
      if (!preview) {
        this.setData(state)
        return
      }
      if (state.status === 'denied') {
        this.setData({ ...state, sessionRetry: false })
        return
      }
      this.setData({
        ...previewPhoto,
        description: session.active() ? state.description : previewPhoto.description,
        selectionMessage: session.active() ? this.data.selectionMessage : previewSessionError,
        sessionRetry: !session.active()
      })
    } catch {
      if (preview || previewBuild()) {
        this.setData({ ...previewPhoto, selectionMessage: previewSessionError, sessionRetry: true })
        return
      }
      this.setData({ status: 'failed', title: '登录失败', description: '暂时无法登录，请稍后重试。', retryLabel: '重试微信登录' })
    }
  },

  retrySession() {
    if (!previewBuild() || this.data.uploading) return
    this.setData({ selectionMessage: '', sessionRetry: false })
    void this.signIn()
  },

  takePhoto() {
    this.choose('camera')
  },

  chooseAlbum() {
    this.choose('album')
  },

  choose(source: 'camera' | 'album') {
    if (this.data.status !== 'ready' || this.data.choosing || this.data.uploading) return
    const preview = previewBuild()
    const active = entrySession?.active()
    if (!preview && !active) {
      this.setData({ imagePath: '', showSettings: false, selectionMessage: '' })
      void this.signIn()
      return
    }
    this.setData({ choosing: true, showSettings: false, selectionMessage: '' })
    wx.chooseMedia({
      count: 1,
      mediaType: ['image'],
      sourceType: [source],
      sizeType: ['original'],
      success: async result => {
        const image = result.tempFiles[0]
        try {
          if (!image) return
          const { validateSelection } = require('../../services/selected-image') as typeof import('../../services/selected-image')
          const imagePath = await validateSelection(image)
          const { newId } = require('../../services/flow-api') as typeof import('../../services/flow-api')
          const id = await newId()
          if (preview || entrySession?.active() === active) {
            const flow = require('../../state/active-flow') as typeof import('../../state/active-flow')
            previousFlowId = flow.startedFlow
            selectionId = id
            this.setData({ imagePath })
          }
        } catch (error) {
          if (preview || entrySession?.active() === active) {
            this.setData({ selectionMessage: error instanceof Error ? error.message : '请选择有效的 JPEG 或 PNG 图片。' })
          }
        } finally {
          this.setData({ choosing: false })
        }
      },
      fail: error => {
        this.setData({ choosing: false })
        if ((!preview && !entrySession?.active()) || /cancel/i.test(error.errMsg)) return
        const denied = /auth deny|auth denied|permission|authorize/i.test(error.errMsg)
        this.setData({
          showSettings: denied,
          selectionMessage: denied
            ? '请在设置中允许相机或相册访问，再重新选择。'
            : '暂时无法选图，请重试。'
        })
      }
    })
  },

  async submit() {
    if (this.data.uploading || this.data.choosing || !selectionId || !this.data.imagePath) return
    const api = require('../../services/flow-api') as typeof import('../../services/flow-api')
    const flow = require('../../state/active-flow') as typeof import('../../state/active-flow')
    const session = loadEntrySession()
    const flowId = selectionId
    const authorize = async (refresh = false) => {
      if (refresh) session.invalidate()
      if (!session.active()) await session.login()
      const active = session.active()
      if (!active) {
        throw new api.FlowError(session.current().status === 'denied' ? 'INTERNAL_ACCESS_DENIED'
          : previewBuild() ? 'PREVIEW_SESSION' : 'SESSION_EXPIRED')
      }
      return active.token
    }
    this.setData({ uploading: true, selectionMessage: '' })
    try {
      const uploaded = await api.upload(await authorize(), flowId, this.data.imagePath, previousFlowId, () => flow.markStarted(flowId))
      flow.beginFlow(uploaded, authorize, this.data.imagePath)
      await new Promise<void>((resolve, reject) => {
        wx.navigateTo({ url: '/pages/confirm/index', success: () => resolve(), fail: reject })
      })
    } catch (error) {
      const code = error instanceof api.FlowError ? error.code : ''
      if (code === 'INTERNAL_ACCESS_DENIED') {
        session.invalidate()
        this.setData({status: 'denied', title: '暂未获得内测资格', description: '仅向受邀账户开放。'})
      } else if (code === 'PREVIEW_SESSION' || (code === 'SESSION_EXPIRED' && previewBuild())) {
        session.invalidate()
        this.setData({
          ...previewPhoto,
          imagePath: this.data.imagePath,
          selectionMessage: previewSessionError,
          sessionRetry: true
        })
      } else if (code === 'SESSION_EXPIRED') {
        session.invalidate()
        await this.signIn()
      } else {
        const messages: Record<string, string> = {
          IMAGE_EXPIRED: '原图已过期，请重新选图。',
          IMAGE_TOO_LARGE: '图片超过限制，请重新选图。',
          IMAGE_UNSUPPORTED: '图片格式不支持，请重新选图。',
          KEY_CONFLICT: '图片已变化，请重新选图。'
        }
        this.setData({ selectionMessage: messages[code] || '暂时无法提交，请重试。' })
      }
    } finally {
      this.setData({ uploading: false })
    }
  },

  openSettings() {
    wx.openSetting({
      fail: () => this.setData({ selectionMessage: '请在微信或系统设置中检查相机或相册权限。' })
    })
  },

  openEval() {
    if (!this.data.showEval) return
    wx.navigateTo({ url: '/pages/eval/index' })
  }
})
