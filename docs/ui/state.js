/* Pure offline interaction model. No media, network, credentials or storage APIs. */
(function (root) {
  'use strict';
  class TalkieMachine {
    constructor() { this.serial = 0; this.events = []; this.reset(); }
    reset() {
      this.stop('重置演示');
      Object.assign(this, { listening:false, connected:true, mediaReady:true, peers:2, permission:true,
        notification:true, enabled:true, sessionValid:true, foreground:true, interrupted:false,
        busy:false, receiving:false, held:false, request:null, lease:null, mic:false, phase:'idle',
        remaining:60, route:'扬声器', notice:'', scenario:'normal' });
      this.log('本地演示已就绪；麦克风默认关闭');
    }
    log(message) { this.events.unshift({time:new Date().toLocaleTimeString('zh-CN',{hour12:false}),message}); this.events=this.events.slice(0,16); }
    get blocked() {
      if (!this.enabled) return '账号已停用';
      if (!this.sessionValid) return '已在另一台设备登录';
      if (!this.foreground) return '锁屏仅听，回到应用后再说话';
      if (!this.connected) return '网络中断，正在重连';
      if (!this.mediaReady) return '语音未接通，暂不能发言';
      if (!this.listening) return '请先开启收听';
      if (!this.permission) return '需要麦克风权限';
      if (this.interrupted) return '来电中，对讲已暂停';
      if (!this.peers) return '暂无家人在线';
      if (this.busy) return '妈妈正在讲话，请稍后重试';
      return '';
    }
    start(source='pointer') {
      if (this.held) return null;
      const blocked=this.blocked;
      if(blocked) { this.log('未申请：'+blocked); return null; }
      this.held=true; this.source=source; this.request=++this.serial; this.phase='waiting'; this.notice='';
      this.log('申请 #'+this.request+'：等待服务器裁决，麦克风关闭'); return this.request;
    }
    grant(id, lease) {
      if(id===this.request && lease===this.lease && this.held && (this.phase==='confirming'||this.phase==='speaking')) {
        this.log('重复授权 #'+id+'：幂等忽略，不释放当前有效话权'); return false;
      }
      if(id!==this.request || !this.held || this.phase!=='waiting' || this.blocked) {
        this.log('拒绝迟到/失效授权 #'+id+'；释放其话权 '+lease+'，保持关麦'); return false;
      }
      this.lease=lease; this.phase='confirming';
      this.log('授权 #'+id+'：先模拟振动确认，仍未开麦'); return true;
    }
    confirm(id, lease) {
      if(id!==this.request || lease!==this.lease || !this.held || this.phase!=='confirming' || this.blocked) {
        this.log('振动回调已失效，保持关麦'); return false;
      }
      this.phase='speaking';this.mic=true;this.remaining=60;this.log('模拟振动已确认 → 模拟开麦；话权 '+lease); return true;
    }
    stop(reason='松手') {
      const active=this.held||this.mic||this.request;
      const id=this.request;
      this.mic=false; this.held=false;this.request=null;this.lease=null;this.phase='idle';
      if(active) this.log(reason+'：先关麦，再取消申请/释放话权 #'+id);
    }
    setListening(value) {
      this.stop(value?'重新开启收听':'停止收听');
      if(value && (!this.enabled||!this.sessionValid)) { this.notice=this.enabled?'请重新登录':'请联系管理员启用账号';return; }
      this.listening=value;this.receiving=false;
      this.log(value?'主动开启收听（模拟），不自动开麦':'用户停止收听；重启后仍需手动开启');
    }
    scenarioTo(value) {
      this.stop('情景切换');this.scenario=value;this.receiving=false;this.notice='';
      Object.assign(this,{connected:true,mediaReady:true,peers:2,permission:true,notification:true,enabled:true,sessionValid:true,busy:false,interrupted:false});
      if(value==='busy') this.busy=true;
      if(value==='silent') this.mediaReady=false;
      if(value==='none') this.peers=0;
      if(value==='offline') this.connected=false;
      if(value==='permission') this.permission=false;
      if(value==='notification') this.notification=false;
      if(value==='interrupt') this.interrupted=true;
      if(value==='disabled') {this.enabled=false;this.listening=false;}
      if(value==='revoked') {this.sessionValid=false;this.listening=false;}
      this.log('模拟情景：'+value);
    }
    disconnect() { this.stop('断线');this.connected=false;this.receiving=false;this.log('本机立即关麦；服务器话权租约应在 3 秒内回收'); }
    reconnect() {this.connected=true;this.mediaReady=true;this.log('连接已恢复；仅恢复用户之前开启的收听，不恢复发言');}
    lock() {this.stop('锁屏/切后台');this.foreground=false;this.log('锁屏仅听；不允许在后台申请话权');}
    unlock() {this.foreground=true;this.log('已回前台；需要重新按住才能讲话');}
    receive() {
      if(!this.listening||!this.connected||!this.mediaReady||this.interrupted||!this.peers||!this.enabled||!this.sessionValid) {this.notice='当前无法接收，请先恢复连接并开启收听';return false;}
      this.stop('妈妈获得话权');this.busy=true;this.receiving=true;this.log('模拟收到妈妈的音频帧 → 显示正在接收音频');return true;
    }
    tick() {if(this.phase!=='speaking')return;this.remaining--;if(this.remaining<=0){this.stop('达到 60 秒上限');this.notice='已到 60 秒，频道已释放；需要重新按住。';}}
  }
  if(typeof module!=='undefined'&&module.exports) module.exports=TalkieMachine;
  else root.TalkieMachine=TalkieMachine;
})(typeof window!=='undefined'?window:globalThis);
