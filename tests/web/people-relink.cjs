const {chromium}=require('playwright');const assert=require('node:assert/strict');
// 人物记忆按录音溯源：纠正说话人链接后重新推导，结果等同于那次录音从没链接过；与操作先后无关。
(async()=>{
  const b=await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH});const p=await b.newPage();
  p.on('pageerror',e=>{throw e;});
  await p.goto(process.env.APP_URL);await p.waitForFunction(()=>typeof database!=='undefined'&&database&&window.peopleMemory);
  const state=await p.evaluate(async()=>{
    const pm=window.peopleMemory,done=tx=>new Promise((r,j)=>{tx.oncomplete=r;tx.onerror=()=>j(tx.error);});
    const audio=n=>btoa('x'.repeat(n));
    const portrait=document.createElement('canvas').toDataURL('image/png');
    const strip=x=>x&&({name:x.name,hotwords:x.hotwords,speech:x.speech,meetings:x.meetings,source:x.source,base:{...x.base,audio:x.base.audio?.size??null}});
    const get=async id=>(await pm.all()).find(x=>x.id===id)||null;
    const addRecording=async r=>{const tx=database.transaction('recordings','readwrite');tx.objectStore('recordings').put(r);await done(tx);};
    // 早先保存的人（没有 base）：直接写入旧格式。
    const legacy={id:'legacy',name:'老王',hotwords:['旧词'],audio:new Blob(['old'],{type:'audio/wav'}),speech:8,source:null,meetings:[],created:1,updated:1};
    await new Promise((res,rej)=>{const r=indexedDB.open('fourhz-people',1);r.onsuccess=()=>{const tx=r.result.transaction('people','readwrite');tx.objectStore('people').put(legacy);tx.oncomplete=res;tx.onerror=rej;};});
    const r0={id:'r0',name:'会议零',created:1000,segments:[{speaker:'1',text:'我是 B'}]};
    const r1={id:'r1',name:'会议一',created:2000,segments:[{speaker:'1',text:'甲说话'},{speaker:'2',text:'被认成 B 的人'}]};
    await addRecording(r0);await addRecording(r1);
    await pm.saveFromMeeting([{label:'1',speaker:'spk_b',knownId:null,name:'B',portrait,hotwords:['b1'],audio:audio(6),speech:6}],r0);
    const B=(await pm.all()).find(x=>x.name==='B');
    await pm.saveFromMeeting([{label:'1',speaker:'spk_a',knownId:null,name:'甲',hotwords:['a1'],audio:audio(7),speech:7},{label:'2',speaker:'spk_x',knownId:B.id,name:'B',hotwords:['X'],audio:audio(20),speech:20}],r1);
    const out={};
    if(B.portrait!==portrait)throw Error('Bound portrait missing from person memory');
    out.polluted=strip(await get(B.id));
    const newId=await pm.relink('r1','2','new');
    out.afterNew={B:strip(await get(B.id)),fresh:strip(await get(newId))};
    await pm.relink('r1','2',null);out.freshAfterIgnore=await get(newId);
    await pm.relink('r1','2',B.id);out.relinked=strip(await get(B.id));
    const jia=(await pm.all()).find(x=>x.name==='甲');
    await pm.relink('r1','1',B.id);out.both=strip(await get(B.id));out.jiaAfter=await get(jia.id);
    await pm.relink('r1','1','legacy');out.legacyLinked=strip(await get('legacy'));
    await pm.relink('r1','1',null);out.legacyBack=strip(await get('legacy'));
    // 转写文字随名字推导；记忆摘要据此刷新。
    let refreshes=0;window.scheduleMemoryRefresh=()=>{refreshes++;};
    const text=async()=>(await new Promise(res=>{const q=database.transaction('recordings').objectStore('recordings').get('r1');q.onsuccess=()=>res(q.result);})).transcript;
    const F=formatSpeakerLabel;
    out.text0=await text();out.expect0=`${F('1')}：甲说话\nB：被认成 B 的人`;
    await pm.relink('r1','2','legacy');out.textLegacy=await text();
    await pm.relink('r1','2',B.id);
    // 单句改归属：第 2 句改到新说话人 3，再改回。
    out.moved=await pm.moveSegment('r1',1,'new');out.textMoved=await text();out.expectMoved=`${F('1')}：甲说话\n${F('3')}：被认成 B 的人`;
    await pm.moveSegment('r1',1,'2');out.textBack=await text();
    out.refreshes=refreshes;out.B=B.id;return out;
  });
  // 1. 服务端把 2 号认成 B：B 被写入热词 X，注册音频拼上这段更长的（20 秒放最前，再接 6 秒）。
  assert.deepEqual(state.polluted.hotwords,['b1','X']);assert.equal(state.polluted.speech,26);
  // 2. 改为新建人物：B 回到只有会议零时的样子；新人物拿走 X。
  assert.deepEqual(state.afterNew.B.hotwords,['b1']);assert.equal(state.afterNew.B.speech,6);
  assert.deepEqual(state.afterNew.B.meetings,[{recordingId:'r0',speaker:'1'}]);
  assert.deepEqual(state.afterNew.fresh.hotwords,['X']);
  // 3. 改为不保存：只由这次分人建出来的新人物被删除。
  assert.equal(state.freshAfterIgnore,null);
  // 4. 改回 B：与最初直接链接的结果一致（顺序无关）。
  assert.deepEqual(state.relinked,state.polluted);
  // 5. 两个说话人链到同一人：内容合并，原来的「甲」被删除。
  assert.deepEqual(state.both.hotwords,['b1','a1','X']);
  assert.deepEqual(state.both.meetings,[{recordingId:'r0',speaker:'1'},{recordingId:'r1',speaker:'1'},{recordingId:'r1',speaker:'2'}]);
  assert.equal(state.jiaAfter,null);
  // 6. 老人物：原有内容作为手动部分保留，链上再撤下后回到原样，不会被删。
  assert.deepEqual(state.legacyLinked.hotwords,['旧词','a1']);
  assert.deepEqual(state.legacyBack.hotwords,['旧词']);assert.equal(state.legacyBack.name,'老王');assert.equal(state.legacyBack.speech,8);
  assert.equal(state.text0,state.expect0);
  assert.equal(state.textLegacy,state.expect0.replace('B：','老王：'));
  assert.equal(state.moved,'3');assert.equal(state.textMoved,state.expectMoved);assert.equal(state.textBack,state.expect0);
  assert.ok(state.refreshes>=3);
  // 7. 录音详情里的「核对说话人」：下拉改链接后人物记忆更新。
  await p.evaluate(async()=>{const r=await new Promise(res=>{const q=database.transaction('recordings').objectStore('recordings').get('r1');q.onsuccess=()=>res(q.result);});openDetail(r);});
  await p.locator('#detailSpeakers').waitFor();
  const selects=p.locator('#detailSpeakerRows select');assert.equal(await selects.count(),3);
  await selects.nth(1).selectOption('new');await p.getByText('已更新人物记忆。').waitFor();
  await p.locator('#segmentEditToggle').click();assert.equal(await p.locator('#detailTranscript .segment-mover').count(),2);
  await p.locator('#detailTranscript .segment-mover').nth(0).selectOption('2');await p.getByText('已调整这句话的说话人。').waitFor();
  assert.equal(await p.locator('#detailTranscript .speaker-tag').nth(0).textContent(),'B');
  const after=await p.evaluate(async id=>(await window.peopleMemory.all()).find(x=>x.id===id).hotwords,state.B);
  assert.deepEqual(after,['b1']);
  await p.reload();
  await p.waitForFunction(()=>window.peopleMemory);
  await p.evaluate(async id=>{await window.peopleMemory.render();await window.peopleMemory.open(id);},state.B);
  assert.ok(await p.locator('#peopleList .person-portrait').count());
  assert.equal(await p.locator('#personName img').evaluate(img=>img.complete&&img.naturalWidth>0),true);
  await b.close();console.log('people relink ok');
})().catch(e=>{console.error(e);process.exit(1);});
