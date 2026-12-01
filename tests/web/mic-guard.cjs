// 录音中麦克风出问题不能悄悄停（2026-11-24 上午的录音：打开同一个 USB 设备上的摄像头后麦克风断了，录音和转写都没声音，页面不报错）：
// 1. 麦克风轨道断了 → 自动接回，录音和转写继续收到声音；
// 2. 录音的音频处理被系统暂停 → 自动恢复；转写自己的音频处理被暂停 → 自动恢复；
// 3. 暂停录音时不检查、不提示；
// 4. 录了很久没有能识别的话 → 提醒靠近或换麦克风；
// 5. 麦克风一直完全没声音 → 重接一次后常驻提示；
// 6. 「记忆」里打开录音，「下载音频」就在原声旁边。
const assert=require('node:assert/strict');
const {chromium}=require('playwright');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']});
  try{
    const context=await browser.newContext({permissions:['microphone'],viewport:{width:1280,height:900}});
    let chunks=0,sessions=0,current='';const stopped=new Set();
    await context.route('**/api/speaker-stream',async route=>{
      const {action,session}=route.request().postDataJSON();
      if(action==='start'){current='guard-'+(++sessions);return route.fulfill({json:{session:current}});}
      if(action==='chunk'){chunks++;return route.fulfill({json:{ok:true}});}
      if(action==='stop'||action==='abort'){stopped.add(session);return route.fulfill({json:{ok:true}});}
      if(action==='poll')return route.fulfill({json:stopped.has(session)?{events:[{type:'done'}],finished:true}:{events:[],finished:false}});
      return route.fulfill({json:{ok:true}});
    });
    await context.addInitScript(()=>{
      localStorage.setItem('fourhz-transcribe-default','true');// 需要时让麦克风变成完全无声（模拟设备在、但一点声音都没有）。
      const original=navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
      navigator.mediaDevices.getUserMedia=async constraints=>{
        if(constraints?.audio&&window.__silentMic){const ctx=new AudioContext(),dest=ctx.createMediaStreamDestination();return dest.stream;}
        return original(constraints);
      };
    });
    const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error.message));
    await page.goto(process.env.APP_URL+'/');
    await page.getByRole('button',{name:'开始录音',exact:true}).click();
    await page.waitForFunction(()=>window.isRecordingActive()&&transcriber?.audioSeconds>1);
    const message=()=>page.locator('#message').innerText();

    // 1. 麦克风轨道断了：自动接回，之后转写照样收到声音、照样往服务端送。
    const oldTrack=await page.evaluateHandle(()=>window.recordingMicTrack());
    await page.evaluate(()=>window.recordingMicTrack().stop());
    await page.waitForFunction(old=>window.recordingMicTrack()&&window.recordingMicTrack()!==old&&window.recordingMicTrack().readyState==='live',oldTrack,{timeout:8000});
    await page.waitForFunction(()=>document.getElementById('message').textContent.includes('麦克风已重新接上'),null,{timeout:5000});
    const before=await page.evaluate(()=>transcriber.audioSeconds),sentBefore=chunks;
    await page.waitForTimeout(2000);
    assert.ok(await page.evaluate(b=>transcriber.audioSeconds>b+1,before),'接回后转写继续收到声音');
    assert.ok(chunks>sentBefore,'接回后继续往服务端送音频');

    // 录音中也能看到、也能换麦克风：底栏的麦克风按钮在，写出实际在用的那支；换了以后录音和转写不断。
    const micButton=page.locator('#micButton');
    assert.ok(await micButton.isVisible()&&await micButton.isEnabled(),'录音中能换麦克风');
    assert.match(await micButton.innerText(),/^麦克风：系统默认（.+）$/);
    const trackBefore=await page.evaluateHandle(()=>window.recordingMicTrack());
    await micButton.click();
    await page.locator('#micMenu [role=option]').nth(1).click();
    await page.waitForFunction(old=>window.recordingMicTrack()!==old&&window.recordingMicTrack().readyState==='live',trackBefore);
    const switched=await page.evaluate(()=>transcriber.audioSeconds);
    await page.waitForTimeout(1500);
    assert.ok(await page.evaluate(b=>transcriber.audioSeconds>b+0.8&&recorder.state==='recording',switched),'换麦克风后录音和转写继续');
    assert.doesNotMatch(await micButton.innerText(),/系统默认/);
    // 2. 录音的音频处理被系统暂停：自动恢复。转写自己的音频处理被暂停：也自动恢复。
    await page.evaluate(()=>recordingMic.context.suspend());
    await page.waitForFunction(()=>recordingMic.context.state==='running',null,{timeout:5000});
    await page.evaluate(()=>transcriber.context.suspend());
    await page.waitForFunction(()=>transcriber.context.state==='running',null,{timeout:5000});

    // 3. 暂停录音：不检查、不提示；继续后两路音频处理都在跑。
    await page.locator('#pauseRecording').click();
    await page.waitForFunction(()=>recorder.state==='paused');
    await page.evaluate(()=>{document.getElementById('message').textContent='';});
    await page.waitForTimeout(7000);
    assert.doesNotMatch(await message(),/麦克风|没收到声音/,'暂停时不提示');
    await page.locator('#pauseRecording').click();
    await page.waitForFunction(()=>recorder.state==='recording'&&transcriber.context.state==='running'&&recordingMic.context.state==='running');

    // 4. 录了很久没有能识别的话：提醒靠近或换麦克风（这里把已录时长拨到 3 分钟以上）。
    await page.evaluate(()=>{transcriber.audioSeconds=200;transcriber.samples=200*16000;});
    await page.waitForFunction(()=>document.getElementById('message').textContent.includes('还没听到能识别的说话声'),null,{timeout:5000});

    // 5. 麦克风一直完全没声音：先重接一次，还是没声音就常驻提示。
    await page.evaluate(()=>{window.__silentMic=true;window.recordingMicTrack().stop();});
    await page.waitForFunction(()=>document.getElementById('message').textContent.includes('麦克风一直没有声音'),null,{timeout:40000});
    assert.equal(await page.locator('#message').getAttribute('data-problem'),'','没声音的提示要常驻（按问题显示）');

    // 6. 保存后在「记忆」里打开：「下载音频」在原声旁边。
    await page.evaluate(()=>{window.__silentMic=false;});
    await page.getByRole('button',{name:'保存',exact:true}).click();
    await page.waitForFunction(async()=>{const r=database.transaction('recordings').objectStore('recordings').count();return new Promise(ok=>{r.onsuccess=()=>ok(r.result>0);});},null,{timeout:30000});
    // 保存后可能弹出说明对话框挡住导航，这里直接打开刚保存的录音详情。
    await page.evaluate(async()=>{const r=database.transaction('recordings').objectStore('recordings').getAll();const all=await new Promise(ok=>{r.onsuccess=()=>ok(r.result);});document.getElementById('noticeDialog')?.close?.();showPage('detail');openDetail(all[0]);});
    await page.locator('#detail').waitFor();
    const download=page.locator('#detail').getByRole('button',{name:'下载音频'});
    await download.waitFor();
    const [player,button]=await Promise.all([page.locator('#player').boundingBox(),download.boundingBox()]);
    assert.ok(Math.abs(button.y-player.y)<120,`下载按钮应在原声旁边：按钮 ${button.y}，播放器 ${player.y}`);
    assert.deepEqual(errors,[]);
    console.log('PASS mic guard: reconnect on ended track, resume suspended audio, quiet while paused, no-speech hint, silent-mic warning, download beside player');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exit(1);});
