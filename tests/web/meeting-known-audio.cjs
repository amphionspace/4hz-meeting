const {chromium}=require('playwright');const assert=require('node:assert/strict');
// 会上认成已知的人、最终注册音频却和他不像（相似度低于 suspect）：录音链接照常，这段不拿来做他的注册音频；改链到别人时照常用。
(async()=>{
  const b=await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH});const p=await b.newPage();
  p.on('pageerror',e=>{throw e;});
  await p.goto(process.env.APP_URL);await p.waitForFunction(()=>typeof database!=='undefined'&&database&&window.peopleMemory);
  const out=await p.evaluate(async()=>{
    const pm=window.peopleMemory,done=tx=>new Promise((r,j)=>{tx.oncomplete=r;tx.onerror=()=>j(tx.error);});
    const audio=n=>btoa('x'.repeat(n));
    const addRecording=async r=>{const tx=database.transaction('recordings','readwrite');tx.objectStore('recordings').put(r);await done(tx);};
    const get=async id=>(await pm.all()).find(x=>x.id===id)||null;
    const r0={id:'k0',name:'会议零',created:1000,segments:[{speaker:'1',text:'我是 B'},{speaker:'2',text:'我是 C'}]};
    const r1={id:'k1',name:'会议一',created:2000,segments:[{speaker:'1',text:'被认成 B'},{speaker:'2',text:'被认成 C'}]};
    await addRecording(r0);await addRecording(r1);
    await pm.saveFromMeeting([{label:'1',speaker:'spk_b',knownId:null,name:'B',hotwords:['b0'],audio:audio(6),speech:6},{label:'2',speaker:'spk_c',knownId:null,name:'C',hotwords:[],audio:audio(7),speech:7}],r0);
    const all=await pm.all(),B=all.find(x=>x.name==='B'),C=all.find(x=>x.name==='C');
    const t=new MeetingTranscriber(()=>{},()=>{});t.thresholds={match:0.5,suspect:0.3};
    t.profiles=[
      {speaker:'spk_x',known:{id:B.id,match:'matched'},suspect:null,voiceprint:{id:B.id,similarity:0.23},name:'B',hotwords:[{word:'bx',reason:'会上'}],audio:audio(20),speech:20},
      {speaker:'spk_y',known:{id:C.id,match:'matched'},suspect:null,voiceprint:{id:C.id,similarity:0.35},name:'C',hotwords:[],audio:audio(9),speech:9},
    ];
    const people=t.people();
    await pm.saveFromMeeting(people,r1);
    const res={unlike:people.map(x=>x.unlike),B:await get(B.id),C:await get(C.id)};
    const fresh=await pm.relink('k1','1','new');res.fresh=await get(fresh);res.Bafter=await get(B.id);
    return {unlike:res.unlike,B:{speech:res.B.speech,hotwords:res.B.hotwords,meetings:res.B.meetings.length},C:{speech:res.C.speech},fresh:{speech:res.fresh.speech},Bafter:{speech:res.Bafter.speech}};
  });
  // 1. 0.23 < 0.3 记为不像；0.35 不算。
  assert.equal(out.unlike[0].similarity,0.23);assert.equal(out.unlike[1],null);
  // 2. B：录音照常链上（热词、会议都有），注册音频仍只有会议零那 6 秒。
  assert.equal(out.B.speech,6);assert.deepEqual(out.B.hotwords,['b0','bx']);assert.equal(out.B.meetings,2);
  // 3. C：0.35 照常拼上（9 秒放最前，再接 7 秒）。
  assert.equal(out.C.speech,16);
  // 4. 这段改链为新人物：新人物照常用它做注册音频。
  assert.equal(out.fresh.speech,20);assert.equal(out.Bafter.speech,6);
  await b.close();console.log('meeting known audio ok');
})().catch(e=>{console.error(e);process.exit(1);});
