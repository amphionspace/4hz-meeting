// 录音中把两个人合并成一个，以及转写断开重连时名单不清空：
// 1. 两个人都在当前会话：点「合并」→ 选人 → 确认，发给服务端 merge_speakers，卡片少一张，他的话归到选中的人；
// 2. 转写断开重连：之前认出的人留在名单里（不会突然一张卡都没有）；
// 3. 重连后同一个人被重新编号：把新编号合并到之前的人（只在本机合并），之后他的话也算到之前的人身上。
const assert=require('node:assert/strict');
const {chromium}=require('playwright');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']});
  try{
    const context=await browser.newContext({permissions:['microphone'],viewport:{width:1440,height:900}});
    const merges=[];let sessions=0,current='',stage=0;const sent=new Map(),stopped=new Set();
    await context.route('**/api/speaker-stream',async route=>{
      const body=route.request().postDataJSON(),{action,session}=body;
      if(action==='start'){current='merge-'+(++sessions);sent.set(current,0);return route.fulfill({json:{session:current}});}
      if(action==='merge'){merges.push([body.from_speaker,body.into_speaker]);stage=Math.max(stage,1);return route.fulfill({json:{ok:true}});}
      if(action==='stop'||action==='abort'){stopped.add(session);return route.fulfill({json:{ok:true}});}
      if(action!=='poll')return route.fulfill({json:{ok:true}});
      if(stopped.has(session)||session!==current)return route.fulfill({json:{events:[{type:'done'}],finished:true}});
      const events=[],n=sent.get(session);
      if(session==='merge-1'&&n<1){sent.set(session,1);events.push({type:'speakers',speakers:[{id:'a',enrolled:true},{id:'b',enrolled:true},{id:'c',enrolled:true}]},
        {type:'transcript',speaker:'a',segment:'s1',start:0,end:2,text:'第一位在说话。'},{type:'transcript',speaker:'b',segment:'s2',start:2,end:4,text:'第二位在说话。'},
        {type:'transcript',speaker:'c',segment:'s3',start:4,end:6,text:'其实我还是第一位。'});}
      // 服务端合并：先发 speaker_merge，再把 c 的话按 a 重发，名单里不再有 c。
      if(session==='merge-1'&&stage>=1&&n<2){sent.set(session,2);events.push({type:'speaker_merge',from_speaker:'c',into_speaker:'a',basis:'client_confirmed_same'},
        {type:'transcript',speaker:'a',segment:'s3',start:4,end:6,text:'其实我还是第一位。'},{type:'speakers',speakers:[{id:'a',enrolled:true},{id:'b',enrolled:true}]});}
      // 重连后的新会话：第二位被重新编号成 d。
      if(session==='merge-2'&&n<1){sent.set(session,1);events.push({type:'speakers',speakers:[{id:'d',enrolled:true}]},{type:'transcript',speaker:'d',segment:'s1',start:0,end:2,text:'重连后第二位又说话了。'});}
      if(session==='merge-2'&&stage>=2&&n<2){sent.set(session,2);events.push({type:'transcript',speaker:'d',segment:'s2',start:2,end:4,text:'合并以后的话。'});}
      return route.fulfill({json:{events,finished:false}});
    });
    await context.addInitScript(()=>{localStorage.setItem('fourhz-transcribe-default','true');});
    const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error.message));
    await page.goto(process.env.APP_URL+'/');
    await page.getByRole('button',{name:'开始录音',exact:true}).click();
    await page.locator('#liveText').getByText('其实我还是第一位。').waitFor();
    if(await page.locator('#recordSpeakers').isHidden())await page.locator('#recordSpeakersToggle').click();
    const cards=page.locator('#recordSpeakerCards .discovery-card');
    await cards.nth(2).waitFor();
    const names=()=>page.locator('#recordSpeakerCards .discovery-name').allInnerTexts();
    assert.deepEqual(await names(),['青竹','远山','晚风']);

    // 1. 当前会话里合并：晚风 → 青竹。
    await page.getByRole('button',{name:'合并晚风'}).click();
    await page.getByLabel('把晚风合并到').selectOption({label:'青竹'});
    await page.locator('.discovery-merge-ok').click();
    assert.match(await page.locator('#confirmTitle').innerText(),/晚风.*青竹/s);
    await page.locator('#confirmButton').click();
    await page.waitForFunction(()=>document.querySelectorAll('#recordSpeakerCards .discovery-card').length===2);
    assert.deepEqual(merges,[['c','a']]);
    assert.deepEqual(await names(),['青竹','远山']);
    const line=page.locator('#liveText .speaker-row',{hasText:'其实我还是第一位。'});
    await page.waitForFunction(()=>[...document.querySelectorAll('#liveText .speaker-row')].some(r=>r.textContent.includes('其实我还是第一位。')&&r.querySelector('.speaker-tag')?.textContent==='青竹'));
    assert.equal(await line.count(),1,'合并后这句话只出现一次');

    // 2. 转写断开重连：之前认出的人还在名单里。
    await page.evaluate(()=>transcriber.lost());
    await page.waitForTimeout(500);
    assert.deepEqual(await names(),['青竹','远山'],'重连时名单不清空');
    // 3. 重连后第二位被重新编号（白鹭），合并到之前的「远山」：只在本机合并，之后他的话也算到远山。
    await page.locator('#liveText').getByText('重连后第二位又说话了。').waitFor({timeout:15000});
    await page.waitForFunction(()=>[...document.querySelectorAll('#recordSpeakerCards .discovery-name')].some(n=>n.textContent==='白鹭'),null,{timeout:8000});
    await page.getByRole('button',{name:'合并白鹭'}).click();
    await page.getByLabel('把白鹭合并到').selectOption({label:'远山'});
    await page.locator('.discovery-merge-ok').click();
    await page.locator('#confirmButton').click();
    await page.waitForFunction(()=>![...document.querySelectorAll('#recordSpeakerCards .discovery-name')].some(n=>n.textContent==='白鹭'));
    assert.equal(merges.length,1,'跨会话的合并不发给服务端');
    stage=2;
    await page.waitForFunction(()=>[...document.querySelectorAll('#liveText .speaker-row')].some(r=>r.textContent.includes('合并以后的话。')&&r.querySelector('.speaker-tag')?.textContent==='远山'),null,{timeout:10000});
    assert.ok(await page.evaluate(()=>[...document.querySelectorAll('#liveText .speaker-row')].some(r=>r.textContent.includes('重连后第二位又说话了。')&&r.querySelector('.speaker-tag')?.textContent==='远山')));
    assert.deepEqual(errors,[]);
    console.log('PASS live merge: server merge for current speakers, roster kept across reconnect, local merge for a renumbered speaker');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exit(1);});
