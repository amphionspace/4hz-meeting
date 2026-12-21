// 录音页「说话人」面板：点名字或「改名」给说话人命名，「移除」后面板、正文分栏和保存的人物里都不再有他。
const assert=require('node:assert/strict');
const {chromium}=require('playwright');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']});
  try{
    const context=await browser.newContext({permissions:['microphone'],viewport:{width:1440,height:900}});
    let emitted=false;
    await context.route('**/api/speaker-stream',async route=>{
      const {action}=route.request().postDataJSON();
      if(action==='start')return route.fulfill({json:{session:'panel-edit'}});
      // 本机中转：移除让出名额；加回时这里模拟人数已满。
      if(action==='speaker')return route.fulfill({json:route.request().postDataJSON().removed?{ok:true}:{ok:false,full:true}});
      if(action==='poll'&&!emitted){emitted=true;return route.fulfill({json:{events:[
        {type:'speakers',speakers:[{id:'spk-a',enrolled:true},{id:'spk-b',enrolled:true}]},
        {type:'enrollment',speaker:'spk-a',audio:'UklGRg=='},{type:'enrollment',speaker:'spk-b',audio:'UklGRg=='},
        {type:'transcript',speaker:'spk-a',segment:1,start:0,text:'第一位在说话。'},
        {type:'transcript',speaker:'spk-b',segment:2,start:1,text:'第二位在说话。'}]}});}
      return route.fulfill({json:{events:[],finished:action==='stop'}});
    });
    await context.addInitScript(()=>{localStorage.setItem('fourhz-transcribe-default','true');});
    const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error.message));
    await page.goto(process.env.APP_URL+'/');
    await page.getByRole('button',{name:'开始录音',exact:true}).click();
    await page.locator('#liveText').getByText('第二位在说话。').waitFor();
    if(await page.locator('#recordSpeakers').isHidden())await page.locator('#recordSpeakersToggle').click();
    const cards=page.locator('#recordSpeakerCards .discovery-card');
    await cards.nth(1).waitFor();
    assert.equal(await cards.count(),2);
    // 点名字改名：卡片和正文标签同步。
    await page.locator('#recordSpeakerCards .discovery-name',{hasText:'远山'}).click();
    await page.locator('#speakerRenameInput').fill('王老师');
    await page.locator('#speakerRenameForm button[type=submit]').click();
    await page.locator('#recordSpeakerCards .discovery-name',{hasText:'王老师'}).waitFor();
    assert.deepEqual(await page.locator('#liveText .speaker-tag').allInnerTexts(),['青竹','王老师']);
    // 「改名」按钮同样可用。
    await page.getByRole('button',{name:'修改青竹的名称'}).first().click();
    await page.locator('#speakerRenameInput').fill('李同学');
    await page.locator('#speakerRenameForm button[type=submit]').click();
    await page.locator('#recordSpeakerCards .discovery-name',{hasText:'李同学'}).waitFor();
    // 移除：先确认；取消不移除，确认后卡片消失、不进保存的人物。
    // 二次确认用页面里的 #confirmDialog（不再用浏览器自带的 confirm）
    const confirmDialog=page.locator('#confirmDialog');
    await page.getByRole('button',{name:'移除王老师'}).click();
    await confirmDialog.getByRole('button',{name:'取消'}).click();
    assert.equal(await cards.count(),2);
    await page.getByRole('button',{name:'移除王老师'}).click();
    assert.match(await page.locator('#confirmTitle').innerText(),/王老师/);
    await page.locator('#confirmButton').click();
    await page.waitForFunction(()=>document.querySelectorAll('#recordSpeakerCards .discovery-card').length===1);
    // 移除的人进「已移除」；人数满了加不回时说明原因，人还留在列表里。
    const removed=page.locator('#recordRemovedSpeakers');
    await removed.waitFor();
    await removed.locator('summary').click();
    await page.getByRole('button',{name:'加回王老师'}).click();
    await page.locator('#recordRemovedStatus').getByText(/人数已满/).waitFor();
    assert.equal(await page.getByRole('button',{name:'加回王老师'}).count(),1);
    assert.ok(await page.evaluate(()=>!transcriber.sessionPeople().some(p=>p.speaker==='spk-b')&&transcriber.sessionPeople().some(p=>p.speaker==='spk-a')));
    // 分栏布局：右侧面板收起，改名、移除在每一栏的标题上。
    await page.locator('.target-columns-quick select').selectOption('3');
    const column=page.locator('#recordSpeakerColumns .target-column',{hasText:'李同学'});
    await column.waitFor();
    await column.getByRole('button',{name:'修改李同学的名称'}).last().click();
    await page.locator('#speakerRenameInput').fill('张老师');
    await page.locator('#speakerRenameForm button[type=submit]').click();
    const renamed=page.locator('#recordSpeakerColumns .target-column',{hasText:'张老师'});
    await renamed.waitFor();
    await renamed.getByRole('button',{name:'移除张老师'}).click();
    assert.match(await page.locator('#confirmTitle').innerText(),/张老师/);
    await page.locator('#confirmButton').click();
    await page.waitForFunction(()=>!document.querySelector('#recordSpeakerColumns .target-column'));
    assert.ok(await page.evaluate(()=>!transcriber.sessionPeople().some(p=>p.speaker==='spk-a')));
    assert.deepEqual(errors,[]);
    console.log('PASS speaker panel: rename by name or button, remove with confirmation');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exit(1);});
