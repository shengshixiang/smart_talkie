/* UI-only simulation. All timers capture a unique request and lease. */
'use strict';
const machine = new TalkieMachine();
const $ = id => document.getElementById(id);
let recoverTimer, receiveTimer, latestRequest=0, scenarioGeneration=0, activePointer=null, nextShort=false;
const labels={normal:'频道空闲',slow:'频道空闲',busy:'妈妈正在讲话',silent:'语音暂未接通',none:'暂无家人在线',offline:'正在重新连接',permission:'需要麦克风权限',notification:'通知权限未允许',disabled:'账号已停用',revoked:'当前会话已失效',interrupt:'来电中，收听暂停'};
function render() {
  const m=machine, blocked=m.blocked;
  $('listen-toggle').setAttribute('aria-checked',String(m.listening));
  $('listen-toggle').disabled=!m.enabled||!m.sessionValid;
  $('connection-title').textContent=!m.enabled?'账号已停用':!m.sessionValid?'已在另一台设备登录':!m.connected?'连接中断 · 正在重连':!m.mediaReady?'已连接 · 语音未通':'已连接 · '+(m.peers+1)+' 人在线';
  $('connection-sub').textContent=!m.connected?'立即停止发言，恢复后仅继续收听':!m.mediaReady?'控制连接正常，未建立可用语音通道':!m.enabled||!m.sessionValid?'会话已撤销，麦克风保持关闭':'信令与语音通道就绪 · 不代表已听到声音';
  $('connection').style.background=!m.connected||!m.mediaReady?'var(--amber-soft)':!m.enabled||!m.sessionValid?'var(--red-soft)':'var(--green-soft)';
  $('dad-status').textContent=m.peers?'在线':'离线';
  $('mom-status').textContent=m.peers?(m.busy?'正在讲话':'在线'):'离线';
  document.querySelectorAll('.presence').forEach((dot,i)=>dot.style.background=i<2&&!m.peers?'#9ca89e':'var(--green)');
  let title=m.listening?'频道空闲':'先开启收听',copy=m.listening?'按住下方按钮，振动确认后再开口。':'主动开启后，才接收家人的实时声音。',button='按住说话',sub=m.listening?'获准振动后开麦':'请先开启收听',tone='';
  if(m.scenario!=='normal'&&m.scenario!=='slow'&&m.scenario!=='notification'){title=labels[m.scenario];copy=blocked||'主动开启收听后，接收家人的实时声音。';}
  if(m.scenario==='offline'&&m.connected){title='连接已恢复';copy='收听按原意愿恢复；发言需重新按住。';}
  if(m.busy){title='妈妈正在讲话';copy=m.receiving?'已模拟收到音频帧 · 本页无真实声音':'有发言人，但尚未收到音频帧。';button='频道占线';sub='不排队，空闲后重新按住';tone='busy';}
  if(!m.peers){button='暂无家人';sub='家人上线后才能说话';}
  if(!m.connected){button='正在重连';sub='不会自动恢复发言';}
  if(!m.mediaReady){button='语音未通';sub='暂不能发言';}
  if(!m.permission){button='需要权限';sub='请先允许麦克风';copy='模拟权限被拒绝；不申请话权、不采集声音。';}
  if(!m.enabled||!m.sessionValid){button='会话不可用';sub='联系管理员或重新登录';copy=!m.enabled?'账号已被管理员停用，请联系管理员。':'另一台手机登录已使本机会话失效，请重新登录。';}
  if(m.interrupted){button='通话打断';sub='等待通话结束';copy='已暂停收听和发言，通话结束后只恢复收听。';}
  if(m.phase==='waiting'||m.phase==='confirming'){title=m.phase==='confirming'?'获准 · 确认振动':'正在申请话权';copy=m.phase==='confirming'?'模拟振动确认完成后才会模拟开麦。':'继续按住；现在还不能说话。';button=m.phase==='confirming'?'确认振动':'请继续按住';sub='松手立即取消';tone='waiting';}
  if(m.mic){title='可以说话了';copy=m.remaining<=5?'还剩 '+m.remaining+' 秒，即将自动结束。':'模拟振动已确认 · 松手结束发言';button='正在讲话';sub='剩余 '+m.remaining+' 秒 · 松手结束';tone='speaking';}
  $('state-title').textContent=title;$('state-copy').textContent=copy;
  $('state-eyebrow').textContent=m.mic?'YOUR VOICE, TO FAMILY':m.busy?'LISTENING TO FAMILY':m.phase==='idle'?'READY WHEN YOU ARE':'WAIT FOR CONFIRMATION';
  $('ptt-title').textContent=button;$('ptt-sub').textContent=sub;$('ptt').dataset.tone=tone;
  const announcement=title+(m.mic&&m.remaining<=5?'，最后五秒，即将自动结束':'');
  if($('state-announcement').textContent!==announcement)$('state-announcement').textContent=announcement;
  $('ptt').setAttribute('aria-disabled',String(Boolean(blocked)));$('ptt').setAttribute('aria-label',button+'。'+(m.mic?'松手结束，最多六十秒':sub)+'。按住空格或 Enter 操作，Escape 取消');
  $('cancel-request').hidden=m.phase!=='waiting'&&m.phase!=='confirming';
  $('listen-description').textContent=!m.listening?'未开启 · 需要你主动操作':m.interrupted?'来电暂停 · 结束后恢复收听':!m.connected?'等待重连 · 恢复后继续收听':!m.notification?'收听中 · 通知权限未允许':'已开启 · 锁屏后也可收听';
  $('audio-route').textContent='◉ '+m.route;$('audio-receive').textContent=m.receiving?'正在接收音频（模拟）':m.listening?'等待音频 · 当前无声':'未接收音频';
  $('mic-indicator').textContent='模拟麦克风：'+(m.mic?'开启':'关闭');$('mic-indicator').style.color=m.mic?'var(--red)':'var(--muted)';
  $('lock-screen').hidden=m.foreground;
  $('talkie-screen').inert=!m.foreground;
  $('login-screen').inert=!m.foreground;
  $('lock-status').textContent=!m.listening?'收听已停止。回到应用后可重新开启。':!m.connected?'连接中断，正在重连；不自动恢复发言。':m.receiving?'妈妈正在讲话 · 模拟收到音频帧':'收听已开启，等待家人讲话。';
  $('action-banner').hidden=!m.notice&&m.notification;
  $('action-banner').textContent=m.notice||'通知权限未允许：请在系统设置允许，以便看到持续收听和停止入口。';
  $('request-id').textContent='请求 '+(m.request?'#'+m.request:'—');
  const log=$('event-log');log.replaceChildren();m.events.slice(0,8).forEach(event=>{const li=document.createElement('li'),time=document.createElement('time');time.textContent=event.time;li.append(time,document.createTextNode(event.message));log.append(li);});
}
function stop(reason){machine.stop(reason);activePointer=null;render();}
function start(source){const id=machine.start(source);if(!id){render();return;} latestRequest=id;render();const delay=machine.scenario==='slow'?1400:420;
  setTimeout(()=>{if(machine.grant(id,'lease-'+id)){render();setTimeout(()=>{if(machine.confirm(id,'lease-'+id)&&nextShort){machine.remaining=5;nextShort=false;$('last-five').textContent='下次模拟最后 5 秒';}render();},90);}else render();},delay);
}
const ptt=$('ptt');
ptt.addEventListener('pointerdown',e=>{if(e.button!==0||activePointer!==null||machine.held)return;e.preventDefault();ptt.focus({preventScroll:true});activePointer=e.pointerId;ptt.setPointerCapture(e.pointerId);start('pointer');});
ptt.addEventListener('pointermove',e=>{if(e.pointerId!==activePointer)return;const r=ptt.getBoundingClientRect();if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)stop('滑出按钮取消');});
ptt.addEventListener('pointerup',e=>{if(e.pointerId===activePointer)stop('松手');});
ptt.addEventListener('pointercancel',()=>stop('触控被系统取消'));
ptt.addEventListener('lostpointercapture',()=>{if(machine.held)stop('失去触控捕获');});
ptt.addEventListener('contextmenu',e=>e.preventDefault());
ptt.addEventListener('keydown',e=>{if(e.code==='Space'||e.code==='Enter'){e.preventDefault();if(!e.repeat)start('keyboard');}});
ptt.addEventListener('keyup',e=>{if((e.code==='Space'||e.code==='Enter')&&machine.source==='keyboard'){e.preventDefault();stop('键盘松开');}});
ptt.addEventListener('blur',()=>{if(machine.held)stop('按钮失焦');});
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&machine.held)stop('Escape 取消');});
window.addEventListener('blur',()=>{if(machine.held)stop('窗口失焦');});
window.addEventListener('pagehide',()=>stop('离开页面'));
document.addEventListener('visibilitychange',()=>{if(document.hidden)stop('页面进入后台');});
$('listen-toggle').onclick=()=>{machine.setListening(!machine.listening);render();};
$('cancel-request').onclick=()=>stop('用户取消');
function scenario(value){scenarioGeneration++;clearTimeout(recoverTimer);clearTimeout(receiveTimer);machine.scenarioTo(value);activePointer=null;render();if(value==='offline'){machine.disconnect();render();const generation=scenarioGeneration;recoverTimer=setTimeout(()=>{if(generation===scenarioGeneration){machine.reconnect();render();}},2400);}}
$('scenario').onchange=e=>scenario(e.target.value);
$('simulate-late').onclick=()=>{machine.grant(latestRequest||999,'expired-lease');render();};
$('simulate-receive').onclick=()=>{if(machine.receive()){clearTimeout(receiveTimer);receiveTimer=setTimeout(()=>{machine.busy=false;machine.receiving=false;if(machine.scenario==='busy'){machine.scenario='normal';$('scenario').value='normal';}machine.log('妈妈结束讲话，频道空闲');render();},5000);}render();};
$('lock').onclick=()=>{machine.lock();render();$('unlock').focus({preventScroll:true});};
$('unlock').onclick=()=>{machine.unlock();render();ptt.focus({preventScroll:true});};
$('lock-stop').onclick=()=>{machine.setListening(false);render();};
$('headphones').onclick=()=>{machine.route=machine.route==='扬声器'?'有线耳机':'扬声器';$('headphones').textContent=machine.route==='扬声器'?'接入耳机':'断开耳机';machine.log('音频路由切换至'+machine.route);render();};
$('permission-button').onclick=()=>{machine.permission=true;if(machine.scenario==='permission'){machine.scenario='normal';$('scenario').value='normal';}machine.log('模拟允许麦克风；需要重新按住，不自动开麦');render();};
$('notify-button').onclick=()=>{machine.notification=true;if(machine.scenario==='notification'){machine.scenario='normal';$('scenario').value='normal';}machine.log('模拟允许通知；真实 Android 需系统权限流程');render();};
$('last-five').textContent='下次模拟最后 5 秒';
$('last-five').onclick=()=>{nextShort=true;$('last-five').textContent='已安排 5 秒倒计时';machine.notice='下次获准讲话后，从最后 5 秒开始模拟；持续按住可验证自动关麦。';render();};
$('reset').onclick=()=>{scenarioGeneration++;clearTimeout(recoverTimer);clearTimeout(receiveTimer);machine.reset();latestRequest=0;activePointer=null;nextShort=false;$('last-five').textContent='下次模拟最后 5 秒';$('scenario').value='normal';$('headphones').textContent='接入耳机';showScreen('talkie');render();};
function showScreen(screen){stop('页面切换');$('talkie-screen').hidden=screen!=='talkie';$('login-screen').hidden=screen!=='login';$('show-talkie').classList.toggle('active',screen==='talkie');$('show-login').classList.toggle('active',screen==='login');if(screen==='login'){$('password').value='';$('login-error').textContent='';}}
$('show-talkie').onclick=()=>showScreen('talkie');$('show-login').onclick=()=>showScreen('login');
$('show-password').onclick=()=>{const visible=$('password').type==='password';$('password').type=visible?'text':'password';$('show-password').textContent=visible?'隐藏':'显示';$('show-password').setAttribute('aria-label',visible?'隐藏密码':'显示密码');};
$('login-form').onsubmit=e=>{e.preventDefault();if(!$('username').value.trim()||!$('password').value){$('login-error').textContent='请填写家庭账号和密码。';(!$('username').value.trim()?$('username'):$('password')).focus();return;}if($('username').value.trim()!=='xiaoming'||$('password').value!=='demo1234'){$('login-error').textContent='账号或密码不正确，请重试或联系管理员。';return;}scenarioGeneration++;clearTimeout(recoverTimer);clearTimeout(receiveTimer);machine.reset();$('scenario').value='normal';showScreen('talkie');machine.log('模拟登录成功；收听默认未开启');render();};
$('settings').onclick=()=>{stop('打开设置');$('settings-dialog').showModal();};
$('logout').onclick=()=>{machine.setListening(false);$('settings-dialog').close();showScreen('login');render();};
setInterval(()=>{if(machine.phase==='speaking'){machine.tick();render();}},1000);
// Read-only diagnostics plus controlled model reference for documented local checks.
window.prototypeState=()=>({phase:machine.phase,mic:machine.mic,held:machine.held,request:machine.request,foreground:machine.foreground,listening:machine.listening,connected:machine.connected});
render();
