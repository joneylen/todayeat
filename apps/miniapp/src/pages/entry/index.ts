type EntrySession = import('../../state/session').SessionState
let entrySession: EntrySession | undefined

function loadEntrySession(): EntrySession {
  if (!entrySession) {
    const { SessionState } = require('../../state/session') as typeof import('../../state/session')
    const { login } = require('../../services/session-api') as typeof import('../../services/session-api')
    const { wechatLogin } = require('../../services/wechat-login') as typeof import('../../services/wechat-login')
    entrySession = new SessionState(() => login(wechatLogin))
  }
  return entrySession
}

Page({
  data: {
    status: 'loading' as import('../../state/session').EntryStatus,
    title: '正在登录',
    description: '',
    imagePath: '',
    choosing: false,
    showSettings: false,
    selectionMessage: ''
  },

  onLoad() {
    void this.signIn()
  },

  onShow() {
    if (entrySession?.current().status === 'ready' && !entrySession.active()) {
      this.setData({ imagePath: '', showSettings: false, selectionMessage: '' })
      void this.signIn()
    }
  },

  async signIn() {
    try {
      const session = loadEntrySession()
      const result = session.login()
      this.setData(session.current())
      this.setData(await result)
    } catch {
      this.setData({ status: 'failed', title: '登录失败', description: '暂时无法登录，请稍后重试。' })
    }
  },

  takePhoto() {
    this.choose('camera')
  },

  chooseAlbum() {
    this.choose('album')
  },

  choose(source: 'camera' | 'album') {
    if (this.data.status !== 'ready' || this.data.choosing) return
    if (!entrySession?.active()) {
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
      success: result => {
        const image = result.tempFiles[0]
        if (entrySession?.active() && image) this.setData({ imagePath: image.tempFilePath })
      },
      fail: error => {
        if (!entrySession?.active() || /cancel/i.test(error.errMsg)) return
        const denied = /auth deny|auth denied|permission|authorize/i.test(error.errMsg)
        this.setData({
          showSettings: denied,
          selectionMessage: denied
            ? '请在设置中允许相机或相册访问，再重新选择。'
            : '暂时无法选图，请重试。'
        })
      },
      complete: () => this.setData({ choosing: false })
    })
  },

  openSettings() {
    wx.openSetting({
      fail: () => this.setData({ selectionMessage: '请在微信或系统设置中检查相机或相册权限。' })
    })
  }
})
