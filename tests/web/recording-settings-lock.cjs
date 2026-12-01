const {chromium}=require('playwright');
const assert=require('node:assert/strict');
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH,args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']});
  const page=await browser.newPage({permissions:['microphone']});
  await page.addInitScript(()=>{window.nativeEvents=[];window.webkit={messageHandlers:{recordingStatus:{postMessage:value=>window.nativeEvents.push(value)}}};});
  await page.goto(process.env.APP_URL);await page.locator('#transcribe').uncheck();await page.locator('#start').click();await page.locator('#stop').waitFor();
  assert.equal(await page.evaluate(()=>window.nativeEvents.some(event=>event.active)),true);
  assert.equal(await page.evaluate(()=>window.nativeEvents.at(-1).recordingPageVisible),true);
  await page.locator('#settingsNav').click();await page.getByText(/修改后的语音设置将在下次录音生效/).waitFor();
  assert.equal(await page.evaluate(()=>window.nativeEvents.at(-1).recordingPageVisible),false);
  assert.equal(await page.locator('#speakerLimit').isDisabled(),false);
  await page.locator('#settingsBack').click();assert.equal(await page.evaluate(()=>window.nativeEvents.at(-1).recordingPageVisible),true);await page.locator('#stop').click();await page.locator('#start').waitFor();
  assert.equal(await page.evaluate(()=>window.nativeEvents.some(event=>event.active===false)),true);
  await page.locator('#settingsNav').click();assert.equal(await page.locator('#recordingSettingsNotice').isHidden(),true);assert.equal(await page.locator('#speakerLimit').isEnabled(),true);
  await browser.close();console.log('recording status and settings lock: passed');
})().catch(error=>{console.error(error);process.exit(1)});
