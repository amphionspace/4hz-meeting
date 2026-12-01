const {chromium} = require('playwright');
const assert = require('node:assert/strict');

(async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH,
    args:['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream']});
  try {
    const context = await browser.newContext({permissions:['microphone']});
    const requests = [], errors = [];
    context.on('request', req => requests.push(new URL(req.url()).pathname));
    await context.addInitScript(() => {
      const open = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
      window.captureRequests = [];
      navigator.mediaDevices.getUserMedia = constraints => {
        window.captureRequests.push({audio:!!constraints.audio,video:!!constraints.video});
        return open(constraints);
      };
    });
    let emitted = false, stopped = false, starts = 0;
    await context.route('**/api/speaker-stream', async route => {
      const {action, speaker_limit} = route.request().postDataJSON();
      if (action === 'start') {
        starts++;
        // 人数上限默认「不限制」：不给会议服务设上限。
        if (speaker_limit !== null) throw new Error('default speaker limit must be unlimited, got '+speaker_limit);
        return route.fulfill({json:{session:'record-only'}});
      }
      if (action === 'poll' && !emitted) {
        emitted = true;
        return route.fulfill({json:{events:[
          {type:'segment', segment:1, turns:[{speaker:'test',start:0,end:1}]},
          {type:'transcript', speaker:'test', segment:1, start:0, text:'录音模式测试。'}
        ]}});
      }
      if (action === 'stop') stopped = true;
      await route.fulfill({json:{events:[],finished:stopped}});
    });
    const page = await context.newPage();
    page.on('pageerror', err => errors.push(err.message));
    await page.goto(process.env.APP_URL);
    assert.deepEqual(await page.evaluate(() => captureRequests), []);
    await page.getByRole('button',{name:'开始录音',exact:true}).click();
    await page.locator('#liveText').getByText('录音模式测试。').waitFor();
    await page.locator('#pauseRecording').click();
    await page.locator('#pauseRecording').click();
    await page.locator('#stop').click();
    await page.waitForFunction(async () => (await records()).some(r =>
      r.audio?.size && r.transcript.includes('录音模式测试。')));
    assert.deepEqual(await page.evaluate(() => captureRequests), [{audio:true,video:false}]);
    assert.equal(context.pages().length, 1);
    // 只剩多人会议：不请求已经去掉的功能（展示游戏、视频、情绪识别、旧的转写服务）。
    const removed = /^\/(?:assets\/(?!logo)|features\/|api\/(?!speaker-stream|conversation-default|health)[a-z-]+)/;
    assert.deepEqual(requests.filter(path => removed.test(path)), []);
    // 关掉实时转写：只录原声，不连会议服务。
    await page.locator('#start').waitFor();
    await page.locator('#transcribe').uncheck();
    const before = starts;
    await page.locator('#start').click();
    await page.locator('#stop').click();
    await page.waitForFunction(async () => (await records()).length === 2);
    assert.equal(starts, before);
    assert.deepEqual(await page.evaluate(() => captureRequests), [{audio:true,video:false},{audio:true,video:false}]);
    assert.deepEqual(errors, []);
    console.log('PASS audio-only isolation, live transcription and saving, transcription off');
  } finally { await browser.close(); }
})().catch(error => {console.error(error); process.exitCode=1;});
