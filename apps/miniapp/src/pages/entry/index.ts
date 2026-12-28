import { login } from '../../services/session-api'
import { wechatLogin } from '../../services/wechat-login'
import { SessionState } from '../../state/session'

const session = new SessionState(() => login(wechatLogin))

Page({
  data: {
    ...session.current(),
    imagePath: '',
    choosing: false,
    showSettings: false,
    selectionMessage: ''
  },

  onLoad() {
    void this.signIn()
  },

  onShow() {
    if (session.current().status === 'ready' && !session.active()) {
      this.setData({ imagePath: '', showSettings: false, selectionMessage: '' })
      void this.signIn()
    }
  },

  async signIn() {
    const result = session.login()
    this.setData(session.current())
    this.setData(await result)
  },

  takePhoto() {
    this.choose('camera')
  },

  chooseAlbum() {
    this.choose('album')
  },

  choose(source: 'camera' | 'album') {
    if (this.data.status !== 'ready' || this.data.choosing) return
    if (!session.active()) {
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
        if (session.active() && image) this.setData({ imagePath: image.tempFilePath })
      },
      fail: error => {
        if (!session.active() || /cancel/i.test(error.errMsg)) return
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
