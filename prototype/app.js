const $ = s => document.querySelector(s)
const main = $('main'), foot = $('footer'), modal = $('dialog')
const assumptions = [
  "保存后离开无法在小程序内重开，只有「再拍一张」回入口。",
  "首次保存窗口为展示后 30 分钟；过期回确认页。最终确认清单仍有效则沿用；失效且原图有效则重识别；原图过期则重选。",
  "葱姜蒜、鲜椒须在清单中才能当主料，不能列为需自备。",
  "可改食材：回确认页；清单仍有效则沿用；改后重新生成并计次。",
  "保存后可换一道，新菜需单独保存。",
  "确认时展示本次照片缩略图。",
  "识别或生成中返回即取消等待，已发起调用仍计次。",
  "杀进程或退出小程序后再进，从入口开始。切后台保留当前页。",
  "内测未准入单列为入口状态。",
  "不展示剩余次数，仅在请求被拒时说明个人或全局超限。"
]
const esc = s => s.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
const btn = (a,t,c='',off=false) => '<button data-act="'+a+'" class="'+c+'" '+(off?'disabled':'')+'>'+t+'</button>'
const primary = (a,t,off) => btn(a,t,'primary',off)
const soft = (a,t) => btn(a,t,'soft')
const img = '<img class="hero" src="food.svg" alt="示例图，两个番茄和两个鸡蛋">'
const icon = path => '<svg viewBox="0 0 24 24" aria-hidden="true">'+path+'</svg>'
const camera = icon('<path d="M3 7h4l2-3h6l2 3h4v13H3Z"/><circle cx="12" cy="13" r="4"/>')
const album = icon('<rect x="3" y="3" width="18" height="18" rx="4"/><circle cx="9" cy="9" r="2"/><path d="m4 18 5-5 3 3 4-5 5 6"/>')
let page='home', items=[], saved=false, version=0, expiry=0, limit='', note='', busy='', timer, editing=false
let scanExpired=false, scanTimedOut=false, scanCheckedMiss=false
let genTimedOut=false, genCheckedMiss=false, swapTimedOut=false, swapCheckedMiss=false
let listInvalid=false, recognizing=false, checkKind='', pendingHit=false
function resetFlow(){
  items=[]; saved=editing=false; version=0; expiry=0; note=''; busy=''
  scanExpired=scanTimedOut=scanCheckedMiss=false
  genTimedOut=genCheckedMiss=swapTimedOut=swapCheckedMiss=false
  listInvalid=recognizing=false; checkKind=''; pendingHit=false; draft=[]
}
function home(){
  clearTimeout(timer); resetFlow(); go('home')
}
function go(next,msg=''){
  page=next; note=msg; render(); main.scrollTop=0
}
function wait(label,done){
  busy=label; render()
  timer=setTimeout(()=>{busy='';done()},850)
}
function checking(){return busy==='正在核对服务端'}
function back(){
  if(busy){
    const was=busy
    clearTimeout(timer); busy=''
    if(was==='正在识别'){recognizing=false; go('preview','已取消识别等待，已发起的调用仍计次。')}
    else if(was==='正在核对服务端') go(page,'已取消核对，仍停留在超时状态。')
    else go(page,'已取消等待，已发起的调用仍计次。')
  } else if(page==='result') edit()
  else if(page==='edit' && editing) go('result')
  else home()
}
$('#back').onclick=back
function edit(){editing=true;listInvalid=false;draft=[...items];go('edit')}
let draft=[]
const spices=['食用油','盐','清水','酱油','生抽','老抽','醋','料酒','白糖','淀粉','胡椒粉','花椒','辣椒粉']
function dish(){
  const egg=items.find(x=>x==='鸡蛋'), tomato=items.find(x=>['番茄','西红柿'].includes(x))
  const alt=version%2
  if(egg && tomato) return alt ?
    [tomato+'蛋花汤',[[tomato,'2 个'],[egg,'2 个'],['清水','500 毫升'],['盐','2 克']],
    [tomato+'洗净切小块，鸡蛋打散。','清水煮开，放入'+tomato+'，煮至变软出汁。','慢慢淋入蛋液，待蛋花凝固、完全熟透后加盐。']] :
    [tomato+'炒鸡蛋',[[tomato,'2 个'],[egg,'2 个'],['食用油','15 毫升'],['盐','2 克']],
    [tomato+'洗净切成小块，鸡蛋打散。','热锅倒入食用油，倒入蛋液，炒至凝固后盛出。','用锅中余油炒软'+tomato+'，倒回鸡蛋，加盐翻炒至熟。']]
  const mains=items.filter(x=>!spices.includes(x))
  if(!mains.length)return null
  const name=mains.map(esc).join('、')
  const rows=mains.map(x=>[x,x==='鸡蛋'?'2 个':'150 克'])
  return alt ? [name+'汤',[...rows,['清水','500 毫升'],['盐','2 克']],['将'+name+'分别处理好，切配或打散备用。','清水煮开，按易熟程度先后加入备好的食材。','煮至完全熟透后加盐。']] :
    ['家常炒'+name,[...rows,['食用油','15 毫升'],['盐','2 克']],['将'+name+'分别处理好，切配或打散备用。','热锅放食用油，按易熟程度先后放入食材。','翻炒至完全熟透，加入盐炒匀。']]
}
function recipe(){
  const [name,rows,steps]=dish()
  const line=([x,q])=>'<div class="line"><span>'+esc(x)+'</span><span>'+q+'</span></div>'
  const own=rows.filter(([x])=>items.includes(x)), extra=rows.filter(([x])=>!items.includes(x))
  return '<div class="kicker">今日推荐</div><h1 style="overflow-wrap:anywhere">'+name+'</h1><h3>配料与用量</h3>'+own.map(line).join('')+
    (extra.length?'<div class="spice"><b>需自备</b>'+extra.map(line).join('')+'</div>':'')+
    '<h3>做法</h3><ol>'+steps.map(x=>'<li>'+x+'</li>').join('')+'</ol>'
}
function timeoutKind(){
  if(page==='scan'&&scanTimedOut)return 'scan'
  if(page==='edit'&&genTimedOut)return 'gen'
  if(page==='result'&&swapTimedOut)return 'swap'
  return ''
}
function needsCheck(kind){
  if(kind==='scan')return scanTimedOut&&!scanCheckedMiss
  if(kind==='gen')return genTimedOut&&!genCheckedMiss
  if(kind==='swap')return swapTimedOut&&!swapCheckedMiss
  return false
}
function render(){
  const entry=!['scan','edit','result'].includes(page)
  $('#title').textContent=entry?'今天吃啥':page==='result'?'菜谱结果':'确认食材'
  $('#back').style.visibility=['home','login','denied'].includes(page)||['正在上传','正在保存','正在登录'].includes(busy)?'hidden':'visible'
  $('#demo').disabled=!!busy
  let body='',actions=''
  const lock=!!busy
  if(busy && page!=='result' && !checking()){
    body='<div class="center"><div class="wait"></div><h2>'+busy+'…</h2>'+(['正在识别','正在生成'].includes(busy)?'<p>返回即取消等待，已发起调用仍计次。</p>':'')+'</div>'
  }else if(page==='home'){
    body='<div class="kicker">拍照找菜谱</div><h1>看看家里有什么？</h1><p>拍下手边的食材，帮你想一道家常菜。</p>'+img+'<p class="center">把食材摆开，尽量拍全、拍清楚</p>'
    actions=primary('camera',camera+'拍照')+soft('album',album+'从相册选择')
  }else if(page==='login'||page==='denied'){
    body=img+(page==='login'?'<h2>微信登录失败</h2><p>请检查网络后重新登录。</p>':'<h2>暂未获得内测资格</h2><p>仅向受邀账户开放。</p>')
    if(page==='login')actions=primary('retryLogin','重试登录')
  }else if(page==='preview'){
    body='<h1>用这张照片？</h1><p>识别后还可以增删食材。</p>'+img+'<p class="center">示例图 · JPEG</p>'
    actions=primary('upload',note.startsWith('上传失败')?'重试上传':'提交识别',!!limit||recognizing||lock)+soft('home','重新选择')
  }else if(page==='scan'){
    const title=scanExpired?'原图已过期，请重新选图':scanTimedOut?'识别超时':(note||'识别未完成')
    body=img+'<h2>'+title+'</h2>'
    const scanOff=recognizing||lock||(!!limit&&(!scanTimedOut||scanCheckedMiss))
    actions=(scanExpired?'':primary('scan','原图重新识别',scanOff))+soft('home','重拍 / 重选',lock)
  }else if(page==='edit'){
    body='<div class="row"><img class="thumb" src="food.svg" alt="本次照片"><div><b>对照照片检查一下</b><p>点 × 删除认错的食材</p></div></div>'
    if(listInvalid){
      body+='<div class="box">清单已失效，原图仍有效。请原图重新识别后再确认食材。</div>'
      actions=primary('rescan','原图重新识别',!!limit||recognizing||lock)+soft('home','重拍 / 重选',lock)
    }else{
      body+='<h3>食材清单 · '+draft.length+' 项</h3>'+
        (draft.length?'<div class="chips">'+draft.map((x,i)=>btn('del'+i,esc(x)+'　×','',lock)).join('')+'</div>':'<div class="box">没有食材，请至少添加一项，或重拍 / 重选。</div>')+
        '<form><input aria-label="食材名称" placeholder="补上漏掉的食材" autocomplete="off"'+(lock?' disabled':'')+'><button'+(lock?' disabled':'')+'>添加</button></form><small>每次一项，最多 20 字，共 20 项</small><p role="alert"></p>'+
        (editing?'<div class="box">修改后需重新生成并计次。清单仍有效则沿用当前确认结果。</div>':'')
      const genLabel=genTimedOut?'重试生成':note.startsWith('生成')?'重试生成':editing?'重新生成（计次）':'生成一道菜'
      const genOff=!draft.length||lock||(!!limit&&(!genTimedOut||genCheckedMiss))
      actions=primary('generate',genLabel,genOff)+soft('home','重拍 / 重选',lock)
    }
  }else if(page==='result'){
    body=recipe()
    const swapOff=lock||(!!limit&&(!swapTimedOut||swapCheckedMiss))
    actions='<div class="row">'+btn('edit','改食材','link',lock)+btn('home','再拍一张','link',lock)+'</div>'+
      '<div class="row">'+btn('swap',busy==='正在换菜'?'换菜中…':swapTimedOut||note.startsWith('换一道')?'重试换一道':'换一道','soft',swapOff)+
      primary('save',saved?'✓ 已保存':busy==='正在保存'?'保存中…':note.startsWith('保存失败')?'重试保存':'保存菜谱',saved||lock)+'</div>'+
      '<p class="center">'+(busy==='正在换菜'?'返回取消等待，已发起调用仍计次':saved?'离开后无法重开，换菜后需另存':'请在展示后 30 分钟内首次保存，过期将回到确认页')+'</p>'
  }
  const checkBanner=checking()?'<div class="alert" role="status">正在核对服务端…本次核对不计次。核对完成前页面只读，当前内容会保留到结果替换完成。</div>':''
  const scanNoteDup=page==='scan'&&note&&(note===((scanExpired?'原图已过期，请重新选图':scanTimedOut?'识别超时':(note||'识别未完成'))))
  main.innerHTML=checkBanner+(limit?'<div class="alert">'+limit+'。请明天再试。'+(page==='result'?'当前菜谱仍可查看和保存。':'')+'</div>':'')+
    (note&&!busy&&!scanNoteDup?'<div class="alert" role="status">'+note+'</div>':'')+body
  foot.innerHTML=actions
}
document.addEventListener('submit',e=>{
  e.preventDefault()
  if(busy||listInvalid)return
  const value=$('input').value.trim()
  const warning=!value?'请输入食材名称':draft.includes(value)?'已在清单里了':Array.from(value).length>20?'请缩短到 20 字以内':!/[\p{L}\p{N}]/u.test(value)?'不能只输入符号':draft.length>=20?'最多添加 20 项':''
  if(warning){$('[role=alert]').textContent=warning;return}
  draft.push(value);go('edit');$('input').focus()
})
function show(html){
  modal.innerHTML=html
  if(!modal.open)modal.showModal()
  modal.scrollTop=0
}
function pick(source){
  show('<h2>'+source+'</h2>'+img+'<p>原型使用示例图，不访问设备。</p>'+primary('preview','使用这张照片')+btn('close','取消','link'))
}
function scan(fail=''){
  if(recognizing)return
  recognizing=true
  scanExpired=fail==='原图已过期，请重新选图'
  if(!fail){scanTimedOut=false;scanCheckedMiss=false}
  page='scan'
  wait('正在识别',()=>{
    recognizing=false
    if(fail && fail!=='empty'){
      if(fail==='识别超时'){scanTimedOut=true;scanCheckedMiss=false}
      return go('scan',fail)
    }
    scanTimedOut=scanCheckedMiss=false
    draft=fail?[]:['鸡蛋','青椒'];editing=false;listInvalid=false;go('edit',fail?'没有识别到食材，可以手动添加。':'')
  })
}
function generate(swap=false,fail=''){
  if(swap){swapTimedOut=false;swapCheckedMiss=false}
  else{genTimedOut=false;genCheckedMiss=false}
  wait(swap?'正在换菜':'正在生成',()=>{
    if(fail){
      if(!swap && fail.startsWith('生成超时')){genTimedOut=true;genCheckedMiss=false}
      if(swap && fail.startsWith('换一道超时')){swapTimedOut=true;swapCheckedMiss=false}
      return go(page,fail)
    }
    if(!swap){
      if(!draft.some(x=>!spices.includes(x)))return go('edit','生成失败，请补充一种主料。')
      items=[...draft];version=0
    }else version++
    saved=false;expiry=Date.now()+1800000;go('result')
  })
}
function startCheck(kind,hit=false){
  if(checking())return
  checkKind=kind; pendingHit=hit
  wait('正在核对服务端',()=>{
    if(pendingHit){
      if(kind==='scan'){
        scanTimedOut=scanCheckedMiss=false
        draft=['鸡蛋','青椒'];editing=false;listInvalid=false
        return go('edit','核对完成，服务端已有识别结果。')
      }
      if(kind==='gen'){
        genTimedOut=genCheckedMiss=false
        if(!draft.some(x=>!spices.includes(x)))return go('edit','生成失败，请补充一种主料。')
        items=[...draft];version=0;saved=false;expiry=Date.now()+1800000
        return go('result','核对完成，服务端已有生成结果。')
      }
      swapTimedOut=swapCheckedMiss=false
      version++;saved=false
      return go('result','核对完成，服务端已有新菜。')
    }
    if(kind==='scan'){scanCheckedMiss=true;return go('scan','核对完成，服务端暂无结果。本次核对不计次，可重新识别。')}
    if(kind==='gen'){genCheckedMiss=true;return go('edit','核对完成，服务端暂无结果。本次核对不计次，可重试生成。')}
    swapCheckedMiss=true;go('result','核对完成，服务端暂无新菜。本次核对不计次，已保留当前菜谱，可重试换一道。')
  })
}
function expireToEdit(validList){
  if(validList){
    draft=[...items];editing=true;listInvalid=false
    go('edit','首次保存已超过 30 分钟，已回到确认页。清单仍有效，可重新生成。')
  }else{
    draft=[];editing=false;listInvalid=true
    go('edit','清单已失效，原图仍有效。请原图重新识别。')
  }
}
function save(fail=false){
  wait('正在保存',()=>{
    if(!saved && Date.now()>=expiry)return expireToEdit(true)
    if(fail)return go('result','保存失败，菜谱仍在，请重试。')
    saved=true;go('result','已保存到云端（模拟）。本期离开后无法重新打开。')
  })
}
function demo(){
  let cases={reset:'重置演示'}
  if(page==='home'||page==='denied'||page==='login')Object.assign(cases,{login:'登录失败',denied:'内测未准入',cam:'拒绝相机',pic:'拒绝相册'})
  if(page==='preview')Object.assign(cases,{uploadFail:'上传失败',large:'图片过大',format:'格式不支持',empty:'识别为空',recognition:'识别失败',timeout:'识别超时',old:'原图过期'})
  if(page==='scan'&&scanTimedOut)Object.assign(cases,{checkHit:'核对后已有结果',checkMiss:'核对后无结果'})
  if(page==='edit'&&!listInvalid)Object.assign(cases,{genFail:'生成失败',genLate:'生成超时'})
  if(page==='edit'&&genTimedOut)Object.assign(cases,{checkHit:'核对后已有结果',checkMiss:'核对后无结果'})
  if(page==='result'){
    Object.assign(cases,{swapFail:'换一道失败',swapLate:'换一道超时'})
    if(swapTimedOut)Object.assign(cases,{checkHit:'核对后已有结果',checkMiss:'核对后无结果'})
    if(!saved)Object.assign(cases,{expireValid:'清单仍有效',expireList:'清单失效·原图有效',expirePhoto:'原图已过期',saveFail:'保存失败'})
  }
  if(['preview','scan','edit','result'].includes(page)){
    if(limit){
      const keep={reset:'重置演示',restore:'模拟次日恢复'}
      if(timeoutKind())Object.assign(keep,{checkHit:'核对后已有结果',checkMiss:'核对后无结果'})
      if(page==='result'&&!saved)Object.assign(keep,{expireValid:'清单仍有效',expireList:'清单失效·原图有效',expirePhoto:'原图已过期',saveFail:'保存失败'})
      cases=keep
    }else Object.assign(cases,{personal:'个人额度耗尽',global:'全局额度耗尽'})
    Object.assign(cases,{quit:'彻底退出再进',background:'切后台后返回'})
  }
  show('<h2>原型演示</h2><p>直接模拟当前页的请求结果。超时后第一次操作会先核对服务端，核对不计次。同一流程同时只识别一次。重置将回到入口。</p><div class="grid">'+Object.entries(cases).map(([a,t])=>btn(a,t)).join('')+'</div><details><summary>已确认结论 10 项</summary><ol>'+assumptions.map(x=>'<li>'+x+'</li>').join('')+'</ol></details>'+soft('close','返回原型'))
}
$('#demo').onclick=demo
let permission=''
document.addEventListener('click',e=>{
  const a=e.target.closest('button')?.dataset.act
  if(!a||busy)return
  if(modal.open)modal.close()
  if(a.startsWith('del')){draft.splice(Number(a.slice(3)),1);go('edit');return}
  switch(a){
    case 'reset':limit='';home();break
    case 'home':home();break
    case 'camera':pick('拍照');break
    case 'album':pick('从相册选择');break
    case 'preview':go('preview');break
    case 'login':case 'denied':go(a);break
    case 'retryLogin':wait('正在登录',home);break
    case 'cam':case 'pic':
      permission=a==='cam'?'相机':'相册'
      show('<h2>'+permission+'权限未开启</h2><p>请前往系统设置，允许访问'+permission+'后再试。</p>'+primary('settings','去设置')+btn('close','取消'));break
    case 'settings':show('<h2>系统设置（模拟）</h2>'+primary('allow','允许访问'+permission)+btn('close','返回'));break
    case 'allow':pick(permission);break
    case 'upload':
      if(recognizing)return
      wait('正在上传',()=>scan());break
    case 'uploadFail':wait('正在上传',()=>go('preview','上传失败，请检查网络后用原图重试。'));break
    case 'large':go('home','图片过大，请重选不超过 8 MiB、1600 万像素的图片。');break
    case 'format':go('home','格式不支持，请选择 JPEG 或 PNG 图片。');break
    case 'scan':
      if(recognizing)return
      if(needsCheck('scan'))startCheck('scan',false)
      else scan()
      break
    case 'rescan':
      if(recognizing)return
      listInvalid=false;scan();break
    case 'empty':scan('empty');break
    case 'recognition':scan('识别失败');break
    case 'timeout':scan('识别超时');break
    case 'old':scan('原图已过期，请重新选图');break
    case 'genFail':generate(false,'生成失败，清单已保留。');break
    case 'genLate':generate(false,'生成超时，清单已保留。');break
    case 'generate':
      if(needsCheck('gen'))startCheck('gen',false)
      else generate()
      break
    case 'swap':
      if(needsCheck('swap'))startCheck('swap',false)
      else generate(true)
      break
    case 'swapFail':generate(true,'换一道失败，已保留当前菜谱，请重试。');break
    case 'swapLate':generate(true,'换一道超时，已保留当前菜谱，请重试。');break
    case 'save':save();break
    case 'saveFail':save(true);break
    case 'expireValid':expireToEdit(true);break
    case 'expireList':expireToEdit(false);break
    case 'expirePhoto':home();go('home','原图已过期，请重新选择图片。');break
    case 'edit':edit();break
    case 'personal':case 'global':limit=a==='personal'?'今日个人额度耗尽':'今日全局额度耗尽';go(page);break
    case 'restore':limit='';go(page);break
    case 'checkHit':case 'checkMiss':
      {const kind=timeoutKind(); if(kind)startCheck(kind,a==='checkHit')}
      break
    case 'quit':home();go('home','已彻底退出，流程已清除。');break
    case 'background':go(page,'仍停留本页');break
  }
})
render()
