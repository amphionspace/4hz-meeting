// 录音页说话人分栏：「每行几列」放在正文顶部按钮行右上角（和设置同步）；每个说话人框自动滚到最新，手动滚动后停 3 秒再滚回。
const assert=require('node:assert/strict');
const {chromium}=require('playwright');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']});
  try{
    const context=await browser.newContext({permissions:['microphone'],viewport:{width:1440,height:900}});
    let emitted=false;
    const lines=Array.from({length:40},(_,i)=>({type:'transcript',speaker:'spk-a',segment:10+i,start:2+i,text:`第一位的第 ${i+1} 句，内容足够长，用来把分栏撑出滚动条。`}));
    await context.route('**/api/speaker-stream',async route=>{
      const {action}=route.request().postDataJSON();
      if(action==='start')return route.fulfill({json:{session:'columns'}});
      if(action==='poll'&&!emitted){emitted=true;return route.fulfill({json:{events:[
        {type:'speakers',speakers:[{id:'spk-a',enrolled:true},{id:'spk-b',enrolled:true}]},
        {type:'transcript',speaker:'spk-b',segment:1,start:0,text:'第二位在说话。'},...lines]}});}
      return route.fulfill({json:{events:[],finished:action==='stop'}});
    });
    await context.addInitScript(()=>{localStorage.setItem('fourhz-transcribe-default','true');});
    const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error.message));
    await page.goto(process.env.APP_URL+'/');
    await page.getByRole('button',{name:'开始录音',exact:true}).click();
    await page.locator('#liveText').getByText('第二位在说话。').waitFor();
    // 右上角的「每行几列」：在按钮行最右边，改了同步到设置。
    const quick=page.getByRole('combobox',{name:'说话人分栏每行列数'});
    await quick.waitFor();
    const filters=await page.locator('#recordSpeakerFilters').boundingBox(), box=await quick.boundingBox();
    assert.ok(box.x+box.width>=filters.x+filters.width-4,'quick layout control sits at the right edge');
    // 选「分栏 · 每行 2 列」：所有说话人直接按 2 列分栏显示，不用再逐个点选。
    await quick.selectOption('2');
    assert.equal(await page.locator('#targetColumnsPerRow').inputValue(),'2');
    await page.waitForFunction(()=>document.querySelectorAll('#recordSpeakerColumns .target-column').length===2);
    assert.equal(await page.locator('#liveText').isHidden(),true);
    const body=page.locator('#recordSpeakerColumns .target-column').filter({hasText:'第一位的第 40 句'}).locator('.target-column-body');
    await body.waitFor();
    const atBottom=()=>body.evaluate(b=>b.scrollHeight-b.clientHeight-b.scrollTop<4);
    await page.waitForFunction(()=>[...document.querySelectorAll('#recordSpeakerColumns .target-column-body')].some(b=>b.scrollHeight>b.clientHeight+40));
    assert.ok(await atBottom(),'column follows the latest text');
    // 手动往上翻：先停住，3 秒后自动滚回最新。
    await body.hover();await page.mouse.wheel(0,-600);
    await page.waitForTimeout(800);
    assert.equal(await atBottom(),false,'manual scroll is respected for a moment');
    await page.waitForFunction(()=>{const b=[...document.querySelectorAll('#recordSpeakerColumns .target-column-body')].find(x=>x.textContent.includes('第一位的第 40 句'));return b&&b.scrollHeight-b.clientHeight-b.scrollTop<4;},null,{timeout:6000});
    // 选回「全部正文」恢复合并正文。
    await quick.selectOption('');
    await page.locator('#liveText').waitFor();
    assert.equal(await page.locator('#recordSpeakerColumns').isHidden(),true);
    assert.deepEqual(errors,[]);
    console.log('PASS speaker columns: quick layout control top-right, auto-scroll with 3s manual pause');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exit(1);});
