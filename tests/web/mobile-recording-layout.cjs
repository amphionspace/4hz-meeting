const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';
const shot = process.env.SHOT || '';

// 手机录音页（真机 362×740）：说话内容要拿到主要空间。2026-11-20 真机上正文只剩一行（16px）：
// 「说话人」面板默认展开、导入 / 设置区录音时还在、「回到最新文字」占位、操作区分两行。
(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 362, height: 740 }, deviceScaleFactor: 2, hasTouch: true, isMobile: true });
  let chunks = 0, stopped = false, sent = false;
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') return reply({ session: 's1', llm: 'ok' });
    if (body.action === 'chunk') { chunks++; return reply({ ok: true }); }
    if (body.action === 'stop') { stopped = true; return reply({ ok: true }); }
    if (body.action === 'poll') {
      const events = [];
      if (chunks >= 3 && !sent) {
        sent = true;
        events.push({ type: 'speakers', speakers: [{ id: 'spk_a', enrolled: false, progress: 1.5, speaker_label: 'spk_1' }] });
        for (let i = 0; i < 30; i++) events.push({ type: 'segment', segment: i, turns: [{ speaker: null, speaker_candidate: 'spk_a', start: i * 3, end: i * 3 + 2, text: `第${i + 1}句：这是一段比较长的会议发言内容，用来检查手机上正文能显示多少。` }] });
      }
      if (stopped) events.push({ type: 'done' });
      return reply({ events, finished: stopped });
    }
    return reply({ ok: true });
  });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => { localStorage.setItem('fourhz-transcribe-default', 'true'); });
  await page.goto(url + '/?client=mobile');
  await page.locator('#start').click();
  await page.getByText('第30句', { exact: false }).first().waitFor();
  await page.waitForTimeout(600);
  const measure = () => page.evaluate(() => {
    const box = id => { const e = document.getElementById(id); if (!e || e.hidden) return null; const r = e.getBoundingClientRect(); return r.height ? { top: r.top, height: r.height, position: getComputedStyle(e).position } : null; };
    const bottom = document.querySelector('#home .card-bottom');
    const actions = document.querySelector('#home .live-actions'), card = document.querySelector('#home .record-card').getBoundingClientRect();
    const overflow = [...actions.children].filter(e => e.offsetParent).some(e => e.getBoundingClientRect().right > card.right - 2);
    return { overflow, live: box('liveText'), panel: box('recordSpeakers'), follow: box('followLatest'), bottom: bottom && getComputedStyle(bottom).display !== 'none' ? bottom.getBoundingClientRect().height : 0 };
  });
  const closed = await measure();
  if (shot) await page.screenshot({ path: shot.replace('.png', '-closed.png') });
  // 正文至少占屏幕高度的一半；面板默认收起；录音时不显示导入 / 设置区。
  assert.ok(closed.live && closed.live.height >= 740 * 0.5, `transcript only ${closed.live?.height}px tall`);
  assert.equal(closed.panel, null, 'speakers panel starts collapsed on phones');
  assert.equal(closed.bottom, 0, 'import / settings hidden while recording');
  assert.equal(closed.overflow, false, '操作行不超出卡片');
  if (closed.follow) assert.equal(closed.follow.position, 'absolute', '「回到最新文字」浮在正文上');

  // 点「说话人」打开面板：盖在正文上方，不把正文挤掉。
  await page.locator('#recordSpeakersToggle').click();
  const open = await measure();
  if (shot) await page.screenshot({ path: shot.replace('.png', '-open.png') });
  assert.ok(open.panel, 'panel opens');
  assert.equal(open.panel.position, 'fixed');
  assert.equal(Math.round(open.live.height), Math.round(closed.live.height), 'opening the panel does not shrink the transcript');
  await page.locator('#recordSpeakersClose').click();
  assert.equal((await measure()).panel, null);
  assert.deepEqual(errors, []);
  await browser.close();
  console.log(`mobile recording layout: passed (transcript ${Math.round(closed.live.height)}px of 740)`);
})().catch(error => { console.error(error); process.exit(1); });
