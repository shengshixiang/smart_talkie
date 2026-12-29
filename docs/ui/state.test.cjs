/* node docs/ui/state.test.cjs — zero dependencies */
const assert=require('node:assert/strict');
const Talkie=require('./state.js');
let checks=0;
function test(name,run){run();console.log('PASS '+name);checks++;}
function ready(){const m=new Talkie();m.setListening(true);return m;}
test('initial state requires active listening',()=>{const m=new Talkie();assert.equal(m.start(),null);assert.equal(m.mic,false);});
test('grant alone cannot open microphone; vibration confirmation required',()=>{const m=ready(),id=m.start();assert.equal(m.mic,false);assert.equal(m.grant(id,'a'),true);assert.equal(m.mic,false);assert.equal(m.confirm(id,'a'),true);assert.equal(m.mic,true);m.stop();assert.equal(m.mic,false);assert.equal(m.lease,null);});
test('early release rejects late grant',()=>{const m=ready(),id=m.start();m.stop('提前松手');assert.equal(m.grant(id,'a'),false);assert.equal(m.confirm(id,'a'),false);assert.equal(m.mic,false);});
test('cancel during vibration rejects its delayed callback',()=>{const m=ready(),id=m.start();m.grant(id,'a');m.stop('取消');assert.equal(m.confirm(id,'a'),false);assert.equal(m.mic,false);});
test('old request cannot grant or confirm a new hold',()=>{const m=ready(),old=m.start();m.stop();const current=m.start();assert.notEqual(old,current);assert.equal(m.grant(old,'old'),false);m.grant(current,'new');assert.equal(m.confirm(current,'old'),false);assert.equal(m.confirm(old,'new'),false);assert.equal(m.confirm(current,'new'),true);});
for(const reason of ['滑出按钮','失焦','pointercancel','lostpointercapture','Escape','页面后台'])test(reason+' invalidates hold',()=>{const m=ready(),id=m.start();m.stop(reason);assert.equal(m.grant(id,'late'),false);assert.equal(m.mic,false);assert.equal(m.held,false);});
for(const scenario of ['busy','silent','none','offline','permission','disabled','revoked','interrupt'])test(scenario+' prevents speech',()=>{const m=ready();m.scenarioTo(scenario);assert.equal(m.start(),null);assert.equal(m.mic,false);});
test('disconnect immediately closes mic; reconnect cannot resume speech',()=>{const m=ready(),id=m.start();m.grant(id,'a');m.confirm(id,'a');m.disconnect();assert.equal(m.mic,false);m.reconnect();assert.equal(m.listening,true);assert.equal(m.held,false);assert.equal(m.grant(id,'a'),false);});
test('lock permits listening only and unlock requires fresh press',()=>{const m=ready(),id=m.start();m.lock();assert.equal(m.listening,true);assert.equal(m.start(),null);assert.equal(m.grant(id,'a'),false);m.unlock();assert.equal(m.mic,false);assert.equal(m.held,false);});
test('all listeners leaving stops existing speech',()=>{const m=ready(),id=m.start();m.grant(id,'a');m.confirm(id,'a');m.scenarioTo('none');assert.equal(m.mic,false);assert.equal(m.start(),null);});
test('audio reception is distinct from connection and listening',()=>{const m=new Talkie();assert.equal(m.connected,true);assert.equal(m.receiving,false);assert.equal(m.receive(),false);m.setListening(true);assert.equal(m.receiving,false);assert.equal(m.receive(),true);assert.equal(m.receiving,true);assert.equal(m.mic,false);});
test('60 seconds forces release and next hold is independent',()=>{const m=ready(),id=m.start();m.grant(id,'a');m.confirm(id,'a');for(let i=0;i<60;i++)m.tick();assert.equal(m.mic,false);assert.equal(m.request,null);assert.ok(m.notice.includes('60'));assert.notEqual(m.start(),id);});
test('reset never reuses request identifiers',()=>{const m=ready(),id=m.start();m.reset();m.setListening(true);const next=m.start();assert.ok(next>id);assert.equal(m.grant(id,'old'),false);});
test('duplicate current grant is idempotent and preserves current lease',()=>{const m=ready(),id=m.start();m.grant(id,'a');assert.equal(m.grant(id,'a'),false);assert.equal(m.lease,'a');m.confirm(id,'a');assert.equal(m.grant(id,'a'),false);assert.equal(m.mic,true);assert.equal(m.lease,'a');assert.ok(m.events[0].message.includes('幂等'));});
test('notification permission is not microphone permission',()=>{const m=ready();m.scenarioTo('notification');assert.equal(m.permission,true);assert.ok(m.start());});
test('stopping service prevents reception after reconnect',()=>{const m=ready();m.setListening(false);m.disconnect();m.reconnect();assert.equal(m.listening,false);assert.equal(m.receive(),false);});
console.log('\n'+checks+' interaction model checks passed. No network or microphone used.');
