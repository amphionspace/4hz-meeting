// Run with the app served on http://127.0.0.1:18765 and Playwright available.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
(async()=>{
 const browser=await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH});
 const page=await browser.newPage();const errors=[];const requests=[];
 page.on('pageerror',error=>errors.push(error.stack));
 await page.route('**/api/conversation-answer',async route=>{
  const body=route.request().postDataJSON();requests.push(body);
  const data=body.question.includes('思维导图') ? [{title:'发布安排',details:['计划在下周发布','提前确认参与人员','安排后续跟进']},{title:'风险与准备',details:['发布前完成测试']}] : body.question.includes('识别话题变化') ? body.excerpts.map((x,i)=>({from:i+1,to:i+1,title:i?'产品测试':'项目发布',summary:x.text,points:[x.text,'确认参与人员','安排后续跟进']})) : {title:'全天回顾',summary:'讨论项目发布与后续安排。',points:['下周发布','准备测试']};await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify({text:JSON.stringify(data)})});
 });
 try{
  await page.goto((process.env.APP_URL||'http://127.0.0.1:18765')+'/');
  await page.evaluate(async()=>{
   localStorage.setItem('conversation-endpoint','http://127.0.0.1:11434/v1');localStorage.setItem('conversation-model','test-model');
   const wav=new ArrayBuffer(44+16000),v=new DataView(wav);const str=(p,s)=>[...s].forEach((c,i)=>v.setUint8(p+i,c.charCodeAt(0)));
   str(0,'RIFF');v.setUint32(4,36+16000,true);str(8,'WAVE');str(12,'fmt ');v.setUint32(16,16,true);v.setUint16(20,1,true);v.setUint16(22,1,true);v.setUint32(24,8000,true);v.setUint32(28,16000,true);v.setUint16(32,2,true);v.setUint16(34,16,true);str(36,'data');v.setUint32(40,16000,true);
   for(let i=0;i<8000;i++)v.setInt16(44+i*2,Math.sin(i*2*Math.PI*440/8000)*10000,true);
   const db=await new Promise((resolve,reject)=>{const req=indexedDB.open('fourhz-audio');req.onsuccess=()=>resolve(req.result);req.onerror=()=>reject(req.error);});
   const tx=db.transaction('recordings','readwrite');const store=tx.objectStore('recordings');const today=new Date(2026,10,9,10,2).getTime();
   store.put({id:'memory-test-a',name:'测试录音甲',created:today,duration:1000,audio:new Blob([wav],{type:'audio/wav'}),transcript:'会议决定下周发布。产品准备测试。',segments:[{text:'会议决定下周发布。',at:0},{text:'产品准备测试。',at:30}]});
   store.put({id:'memory-test-b',name:'测试录音乙',created:today-60000,duration:1000,audio:new Blob([wav],{type:'audio/wav'}),transcript:'产品准备测试。'});
   store.put({id:'memory-test-c',name:'测试录音丙',created:today-86400000,duration:1000,audio:new Blob([wav],{type:'audio/wav'}),transcript:''});
   await new Promise((resolve,reject)=>{tx.oncomplete=resolve;tx.onerror=()=>reject(tx.error);});db.close();
  });
  await page.reload();await page.locator('#historyNav').click();
  await page.waitForFunction(()=>document.querySelectorAll('.memory-row').length===4 && !document.querySelector('#memoryGenerate').disabled).catch(async e=>{console.log('status',await page.locator('#memoryStatus').innerText(),'rows',await page.locator('.memory-row').count(),'errors',errors,'requests',requests.length);throw e;});assert.equal(await page.locator('.memory-day').count(),2);assert.equal(await page.locator('.memory-meeting').count(),3);assert.equal(await page.locator('#memoryDate').count(),0);
  assert.match(await page.locator('.memory-day').first().innerText(),/2 场会议/);assert.match(await page.locator('.memory-meeting').first().innerText(),/2 个话题/);
  await page.locator('#memorySearch').fill('会议决定下周发布');assert.equal(await page.locator('.memory-row').count(),1);await page.locator('#memorySearch').fill('');
  const originalUntouched=await page.evaluate(async()=>{const db=await new Promise(r=>{const q=indexedDB.open('fourhz-audio');q.onsuccess=()=>r(q.result)});const rec=await new Promise(r=>{const q=db.transaction('recordings').objectStore('recordings').get('memory-test-a');q.onsuccess=()=>r(q.result)});return !!rec.audio && !rec.memoryWork && !rec.memoryTopics;});assert.ok(originalUntouched,'original recording is not rewritten');
  assert.equal(requests.length,3);assert.ok(requests.every(r=>r.excerpts.every(x=>!('audio' in x))));
  await page.locator('.memory-day-summary').first().click();assert.match(await page.locator('#dailyContent').innerText(),/当天主题/);assert.match(await page.locator('#dailyContent').innerText(),/下周发布/);assert.equal(await page.locator('.daily-fragment').count(),3);
  await page.locator('.daily-fragment').nth(1).click();await page.locator('#memorySummary').waitFor({state:'visible'});assert.match(await page.locator('#memorySummary').innerText(),/下周发布/);assert.match(await page.locator('#detailTranscript').innerText(),/会议决定下周发布/);
  await page.locator('#memoryMapTab').click();await page.waitForFunction(()=>document.querySelector('#memoryMap')?.textContent.includes('发布安排'));assert.match(await page.locator('#memoryMap').innerText(),/下周发布/);assert.equal(await page.locator('#memorySummary').isVisible(),false);await page.waitForFunction(()=>document.querySelectorAll('.memory-map-lines path').length>0);const connections=await page.locator('.memory-map-lines path').count();assert.equal(connections,(await page.locator('.map-group-label').count())+(await page.locator('.map-leaf').count()));assert.match(await page.locator('#memoryMap').innerText(),/发布安排/);assert.match(await page.locator('#memoryMap').innerText(),/计划在下周发布/);assert.doesNotMatch(await page.locator('#memoryMap').innerText(),/会议决定下周发布。/);assert.ok(connections>=3);assert.ok((await page.locator('.memory-map-lines path').evaluateAll(paths=>new Set(paths.map(p=>p.getAttribute('stroke'))).size))>=3);const mapGeometry=await page.locator('.memory-map-canvas').evaluate(c=>{const root=c.querySelector('.map-root').getBoundingClientRect(),frame=c.getBoundingClientRect(),path=c.querySelector('path'),p=path.getPointAtLength(0);return Math.abs(frame.left+p.x-root.right)<2;});assert.ok(mapGeometry,'connector starts at the root');await page.locator('#memoryMap').screenshot({path:require('node:path').join(require('node:os').tmpdir(),'fourhz-memory-map-test.png')});const downloadPromise=page.waitForEvent('download');await page.locator('#memoryMapExport').click();const download=await downloadPromise;assert.equal(download.suggestedFilename(),'项目发布_2026-11-09.png');const exported=require('node:path').join(require('node:os').tmpdir(),'fourhz-memory-map-export.png');await download.saveAs(exported);assert.ok(require('node:fs').statSync(exported).size>1000);
  const audio=await page.locator('#player').evaluate(async p=>{await new Promise((resolve,reject)=>{if(p.readyState>=1)return resolve();p.addEventListener('loadedmetadata',resolve,{once:true});p.addEventListener('error',()=>reject(Error('audio failed to load')),{once:true});});await p.play();await new Promise(resolve=>setTimeout(resolve,250));const result={duration:p.duration,currentTime:p.currentTime,paused:p.paused};p.pause();return result;});
  assert.ok(audio.duration>0.9&&audio.currentTime>0&&!audio.paused,JSON.stringify(audio));
  const mindmapCalls=requests.filter(x=>x.question.includes('思维导图')).length;await page.reload();await page.locator('#historyNav').click();await page.locator('.memory-day-summary').click();await page.locator('.daily-fragment').nth(1).click();await page.locator('#memoryMapTab').click();await page.waitForFunction(()=>document.querySelector('#memoryMap')?.textContent.includes('发布安排'));assert.equal(requests.filter(x=>x.question.includes('思维导图')).length,mindmapCalls,'generated map persists on reload');await page.locator('#back').click();assert.match(await page.locator('.memory-row').first().innerText(),/项目发布/);await page.locator('.memory-day-summary').first().click();assert.match(await page.locator('#dailyContent').innerText(),/下周发布/);
  assert.deepEqual(errors,[]);console.log('PASS: meetings grouped by day, search, automatic topic generation, daily summary, detail, mind map, transcript, audio playback, and persistence');
 }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
