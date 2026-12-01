const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';
const HINT = '还认不出是谁在说话';

// 一个人都还没认出来时，句子都没署名；服务端说这些话太吵（segment.turns[].note），页面要提醒一次怎么办，
// 不然看起来就是「一直不分人」。安静时（太短、能用）不提醒；已经认出人之后，没署名的太吵的话也不再这样提醒。
async function run(browser, script) {
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } });
  const queue = [{ type: 'ready', session_id: 'a1', sample_rate: 16000, reference_ready_seconds: 2 }];
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') return reply({ session: 's1', llm: 'ok' });
    if (body.action === 'poll') return reply({ events: queue.splice(0), finished: false });
    return reply({ ok: true });
  });
  const page = await context.newPage();
  const errors = []; page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => { localStorage.setItem('fourhz-transcribe-default', 'true'); });
  await page.route('**/api/background-upload', route => route.fulfill({ status: 503 }));
  await page.goto(url + '/?client=desktop');
  await page.locator('#start').click();
  await page.waitForFunction(() => typeof transcriber !== 'undefined' && transcriber?.active && transcriber.ok, null, { timeout: 20000 });
  await page.evaluate(() => { const show = transcriber.onStatus; window.statusLog = []; transcriber.onStatus = m => { statusLog.push(m); show(m); }; });
  let n = 0;
  const say = (note, speaker = null) => {
    const start = n * 3;
    queue.push({ type: 'segment', segment: n, start, end: start + 2.5, turns: [{ start, end: start + 2.5, speaker, text: `第${n + 1}句话。`, note }] });
    n++;
  };
  await script({ page, queue, say, flush: () => page.waitForTimeout(1500) });
  const hints = await page.evaluate(hint => statusLog.filter(m => m.includes(hint)), HINT);
  assert.deepEqual(errors, []);
  await context.close();
  return hints;
}

(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });

  // 车里：一个人都没认出来，句句太吵，夹着太短的。第 4 句太吵时提醒，之后不再重复。
  const noisy = await run(browser, async ({ page, say, flush }) => {
    for (const note of ['noisy', 'noisy', 'short', 'noisy']) say(note);
    await flush();
    assert.equal(await page.evaluate(hint => statusLog.filter(m => m.includes(hint)).length, HINT), 0, '6 句里还不到 4 句太吵，不该提醒');
    say('noisy');
    await page.locator('#message', { hasText: HINT }).waitFor({ timeout: 10000 });
    for (let i = 0; i < 6; i++) say('noisy');
    await flush();
  });
  assert.equal(noisy.length, 1, '同一场只提醒一次');
  assert.match(noisy[0], /靠近麦克风|安静的地方/);

  // 安静：没署名的话只是太短或能用，不提醒。
  const quiet = await run(browser, async ({ say, flush }) => {
    for (const note of ['short', null, 'short', null, 'short', 'short']) say(note);
    await flush();
  });
  assert.equal(quiet.length, 0);

  // 已经认出人之后：没署名的太吵的话多是远处别人的声音，不按「认不出人」提醒。
  const enrolled = await run(browser, async ({ queue, say, flush }) => {
    queue.push({ type: 'speakers', speakers: [{ id: 'spk_a', enrolled: true, progress: 1, first_ready: 2 }] });
    say(null, 'spk_a');
    for (let i = 0; i < 6; i++) say('noisy');
    await flush();
  });
  assert.equal(enrolled.length, 0);

  await browser.close();
  console.log('meeting noisy before enroll hint: passed');
})().catch(error => { console.error(error); process.exit(1); });
