/* Paste/run via browser eval on index.html. Synthetic DOM-event regression checks,
   complementary to trusted keyboard/pointer and viewport checks in VALIDATION.md. */
(async()=>{
 const results=[];
 const expect=(name,value)=>{if(!value)throw new Error(name);results.push({name,passed:true});};
 const wait=ms=>new Promise(resolve=>setTimeout(resolve,ms));
 const button=document.getElementById('ptt');
 const key=(type,code='Space')=>button.dispatchEvent(new KeyboardEvent(type,{code,key:code==='Space'?' ':'Enter',bubbles:true}));
 document.getElementById('reset').click();document.getElementById('listen-toggle').click();
 button.focus();key('keydown');expect('waiting does not open microphone',prototypeState().mic===false&&prototypeState().phase==='waiting');
 await wait(600);expect('grant and vibration confirmation enable simulated mic',prototypeState().mic&&prototypeState().phase==='speaking');
 key('keyup');expect('keyup closes mic synchronously',!prototypeState().mic&&!prototypeState().held);
 document.getElementById('scenario').value='slow';document.getElementById('scenario').dispatchEvent(new Event('change'));button.focus();key('keydown');key('keyup');
 await wait(1550);expect('late grant after early release is discarded',!prototypeState().mic&&prototypeState().request===null);
 button.focus();key('keydown');button.dispatchEvent(new PointerEvent('pointercancel',{pointerType:'touch',bubbles:true}));
 await wait(1550);expect('synthetic touch pointercancel invalidates pending grant',!prototypeState().mic&&!prototypeState().held);
 button.focus();key('keydown');document.getElementById('scenario').focus();
 await wait(1550);expect('blur invalidates pending grant',!prototypeState().mic&&!prototypeState().held);
 document.getElementById('lock').click();expect('lock keeps listening but closes mic',!prototypeState().foreground&&prototypeState().listening&&!prototypeState().mic);
 expect('underlying app inert on lock',document.getElementById('talkie-screen').inert);
 document.getElementById('lock-stop').click();expect('notification stop clears listening intent',!prototypeState().listening);
 document.getElementById('unlock').click();expect('unlock does not resume speech',prototypeState().foreground&&!prototypeState().mic);
 document.getElementById('listen-toggle').click();document.getElementById('scenario').value='offline';document.getElementById('scenario').dispatchEvent(new Event('change'));
 expect('disconnect closes mic',!prototypeState().connected&&!prototypeState().mic);
 await wait(2600);expect('reconnect preserves listening only',prototypeState().connected&&prototypeState().listening&&!prototypeState().mic&&!prototypeState().held);
 for(const scenario of ['busy','silent','none','permission','disabled','revoked','interrupt']){
  document.getElementById('scenario').value=scenario;document.getElementById('scenario').dispatchEvent(new Event('change'));button.focus();key('keydown');
  expect(scenario+' blocks speech',!prototypeState().mic&&!prototypeState().held);key('keyup');
 }
 document.getElementById('reset').click();return JSON.stringify({kind:'synthetic DOM regression',results,count:results.length});
})()
