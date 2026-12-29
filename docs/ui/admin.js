'use strict';
const $=id=>document.getElementById(id);
const initialMembers=()=>[
  {id:1,name:'爸爸',username:'baba',enabled:true,online:true,listening:true,speaking:false},
  {id:2,name:'妈妈',username:'mama',enabled:true,online:true,listening:true,speaking:true},
  {id:3,name:'小明',username:'xiaoming',enabled:true,online:true,listening:false,speaking:false},
  {id:4,name:'爷爷',username:'yeye',enabled:false,online:false,listening:false,speaking:false}
];
let members=initialMembers(),audit=[],selection=null,serial=4,toastTimer;
function record(message){audit.unshift({time:new Date().toLocaleTimeString('zh-CN',{hour12:false}),message});}
record('演示数据已载入 · 未连接真实管理服务');
function toast(message){$('toast').textContent=message;$('toast').hidden=false;clearTimeout(toastTimer);toastTimer=setTimeout(()=>$('toast').hidden=true,4500);}
function cell(text){const td=document.createElement('td');td.textContent=text;return td;}
function render(){
 $('member-count').textContent=members.length;$('online-count').textContent=members.filter(m=>m.online).length+' 人';$('speaker-name').textContent=members.find(m=>m.speaking)?.name||'频道空闲';
 const rows=$('member-rows');rows.replaceChildren();const query=$('member-search').value.trim().toLowerCase();
 members.filter(m=>(m.name+m.username).toLowerCase().includes(query)).forEach(m=>{
   const tr=document.createElement('tr'),person=document.createElement('td'),wrap=document.createElement('div');wrap.className='person';
   const avatar=document.createElement('span');avatar.className='avatar '+(['green','lavender','sand'][m.id%3]);avatar.textContent=m.name.slice(0,1);avatar.setAttribute('aria-hidden','true');
   const label=document.createElement('div');label.append(document.createTextNode(m.name));const small=document.createElement('small');small.textContent=m.username;label.append(small);wrap.append(avatar,label);person.append(wrap);tr.append(person);
   const status=document.createElement('td'),badge=document.createElement('span');badge.className='badge '+(m.enabled?'':'red');badge.textContent=m.enabled?'已启用':'已停用';status.append(badge);tr.append(status);
   tr.append(cell(!m.online?'未连接':m.speaking?'正在讲话 · 正在收听':m.listening?'已连接 · 已开启收听':'已连接 · 未开启收听'));
   const actions=document.createElement('td'),group=document.createElement('div');group.className='row-actions';
   [['reset','重置密码'],['toggle',m.enabled?'停用':'启用'],['kick','强制下线']].forEach(([action,title])=>{const button=document.createElement('button');button.className='secondary';button.textContent=title;button.setAttribute('aria-label',title+'：'+m.name);button.dataset.memberId=m.id;button.dataset.action=action;button.disabled=action==='kick'&&!m.online;button.onclick=()=>openAction(m.id,action);group.append(button);});
   actions.append(group);tr.append(actions);rows.append(tr);
 });
 $('empty-members').hidden=Boolean(rows.children.length);const list=$('audit-list');list.replaceChildren();audit.slice(0,10).forEach(a=>{const li=document.createElement('li'),time=document.createElement('time');time.textContent=a.time;li.append(time,document.createTextNode(a.message));list.append(li);});
}
$('admin-login-form').onsubmit=e=>{e.preventDefault();if($('admin-password').value!=='admin-demo'||$('totp').value!=='123456'){$('auth-error').textContent='管理密码或验证码不正确。仅使用页面给出的演示值。';return;}$('admin-auth').hidden=true;$('admin-dashboard').hidden=false;$('admin-logout').hidden=false;$('admin-password').value='';$('totp').value='';record('模拟管理员通过密码与动态验证码验证');render();$('new-member').focus();};
$('admin-logout').onclick=()=>{document.querySelectorAll('dialog[open]').forEach(d=>d.close());$('admin-dashboard').hidden=true;$('admin-auth').hidden=false;$('admin-logout').hidden=true;$('auth-error').textContent='';$('admin-password').focus();toast('已退出模拟管理会话');};
document.querySelectorAll('[data-close]').forEach(b=>b.onclick=()=>$(b.dataset.close).close());
$('new-member').onclick=()=>{$('create-form').reset();$('create-error').textContent='';$('create-dialog').showModal();$('member-name').focus();};
$('create-form').onsubmit=e=>{e.preventDefault();const name=$('member-name').value.trim(),username=$('member-username').value.trim(),password=$('initial-password').value;
 if(!name||name.length>12){$('create-error').textContent='请输入 1–12 字的显示称呼。';$('member-name').focus();return;}
 if(!/^[a-z][a-z0-9_]{2,23}$/.test(username)){$('create-error').textContent='账号需为 3–24 位小写字母、数字或下划线，以字母开头。';$('member-username').focus();return;}
 if(members.some(m=>m.username===username)){$('create-error').textContent='这个登录账号已存在，请换一个。';$('member-username').focus();return;}
 if(password.length<8){$('create-error').textContent='演示密码至少需要 8 位。';$('initial-password').focus();return;}
 members.push({id:++serial,name,username,enabled:true,online:false,listening:false,speaking:false});$('initial-password').value='';record('创建成员 '+name+'（'+username+'）');$('create-dialog').close();$('member-search').value='';render();toast('已创建模拟账号：'+username+'。密码不保存在原型中。');};
function openAction(id,action){const member=members.find(m=>m.id===id);selection={id,action};$('action-form').reset();$('action-error').textContent='';$('reset-fields').hidden=action!=='reset';
 const title=action==='reset'?'重置密码':action==='kick'?'强制下线':member.enabled?'停用账号':'启用账号';
 $('action-title').textContent=title+' · '+member.name;
 $('action-description').textContent=action==='reset'?'重置后，'+member.name+' 的当前会话将立即撤销，正在讲话会停止。请私下告知新密码。':action==='kick'?'将立即撤销 '+member.name+' 的当前会话并收回话权。账号仍可重新登录。':member.enabled?'停用后，'+member.name+' 立即下线、停止发言，且无法再次登录。':'启用后，'+member.name+' 可重新登录；不会自动连接或恢复发言。';
 $('confirm-action').textContent='确认'+title;$('confirm-action').classList.toggle('danger',action!=='toggle'||member.enabled);$('action-dialog').showModal();}
$('action-form').onsubmit=e=>{e.preventDefault();if(!selection)return;const m=members.find(m=>m.id===selection.id),action=selection.action;
 if(action==='reset'&&$('new-password').value.length<8){$('action-error').textContent='新的演示密码至少需要 8 位。';$('new-password').focus();return;}
 const label=action==='reset'?'重置密码并撤销会话':action==='kick'?'强制下线并收回话权':m.enabled?'停用并撤销会话':'启用账号';
 if(action==='toggle')m.enabled=!m.enabled;
 if(action!=='toggle'||!m.enabled){m.online=false;m.listening=false;m.speaking=false;}
 $('new-password').value='';record(label+'：'+m.name);$('action-dialog').close();selection=null;render();document.querySelector('[data-member-id="'+m.id+'"][data-action="'+action+'"]')?.focus();toast('模拟已完成：'+label+' · '+m.name);};
$('member-search').oninput=render;render();
