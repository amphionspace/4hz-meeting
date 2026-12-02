const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 录音页转写的阅读顺序与去重（事件顺序取自真实多人回归）：
// 1. 一个人都还没注册时，普通识别的原文直接显示在正文里（不挤在下方「未确认说话人」小框）。
// 2. 按人转写带的是整段的起止时间；同一段里两个人说话，按服务端轮次里各自开口的时间排先后（后到的先说者也排前面）。
// 3. 本段分人的文字已覆盖原文大半时，原文不再显示，同一句话不会在正文和下方各出现一次。
// 4. 保存：整段都没有分人结果的原文作为不分人的文字保存（短句没人攒够声音注册时，记录里不能一个字都没有）；
//    有分人结果的段不存原文。
async function record(page) {
  return page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-audio'); q.onsuccess = () => r(q.result); });
    const all = await new Promise(r => { const q = db.transaction('recordings').objectStore('recordings').getAll(); q.onsuccess = () => r(q.result); });
    db.close();
    return all[0] ? { transcript: all[0].transcript, segments: all[0].segments } : null;
  });
}
const rows = page => page.locator('#liveText .speaker-row, #unassignedRows .speaker-row').evaluateAll(list => list.map(row => [
  row.closest('#unassignedRows') ? 'below' : 'main',
  row.querySelector('.speaker-tag')?.hidden ? '' : row.querySelector('.speaker-tag')?.textContent || '',
  row.querySelector('.speaker-body')?.textContent || '',
]));

(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } });
  const stops = []; let stage = 0, sent = 0;
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') return reply({ session: 's1', llm: 'ok' });
    if (['chunk', 'hotwords', 'abort'].includes(body.action)) return reply({ ok: true });
    if (body.action === 'stop') { stops.push(body.session); return reply({ ok: true }); }
    if (body.action === 'poll') {
      const events = [];
      if (sent < 1) { sent = 1; events.push({ type: 'ready', session_id: 'a1', sample_rate: 16000, plain_transcript: true, reference_ready_seconds: 3 },
        { type: 'speakers', speakers: [{ id: 'spk_a', enrolled: false, progress: 2.1 }] },
        // 服务端分段：这段时间是 spk_a 在说（他还没注册好，没有按人的文字）。
        { type: 'segment', segment: 'seg-0', start: 1, end: 6, turns: [{ start: 1.2, end: 5.6, speaker: 'spk_a', text: '' }] },
        { type: 'plain_transcript', segment: 'seg-0', start: 1, end: 6, text: '开始吧，我先说两句。' }); }
      if (stage >= 1 && sent < 2) { sent = 2; events.push(
        { type: 'speakers', speakers: [{ id: 'spk_a', enrolled: true }, { id: 'spk_b', enrolled: true }] },
        { type: 'segment', segment: 'seg-1', start: 7, end: 11, turns: [{ start: 7.3, end: 8.4, speaker: 'spk_a', text: '' }, { start: 9, end: 10.2, speaker: 'spk_b', text: '' }] },
        { type: 'plain_transcript', segment: 'seg-1', start: 7, end: 11, text: '这个方案可以，预算够吗？' },
        // 后说的人的转写先到
        { type: 'transcript', speaker: 'spk_b', segment: 'seg-1', start: 7, end: 11, text: '预算够吗？' },
        { type: 'transcript', speaker: 'spk_a', segment: 'seg-1', start: 7, end: 11, text: '这个方案可以。' },
        // 下一段原文两句：前一句 A 说的（按人转写有），后一句是还没认出的人说的，只有原文
        { type: 'plain_transcript', segment: 'seg-2', start: 11, end: 15, text: '时间有点紧。我是新来的。' },
        { type: 'transcript', speaker: 'spk_a', segment: 'seg-2', start: 11, end: 15, text: '时间有点紧。' }); }
      const finished = stops.length > 0;
      if (finished) events.push({ type: 'done' });
      return reply({ events, finished });
    }
    return route.fulfill({ status: 400, body: '{}' });
  });
  const page = await context.newPage();
  const errors = []; page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => { localStorage.setItem('fourhz-transcribe-default', 'true'); });
  await page.route('**/api/background-upload', route => route.fulfill({ status: 503 }));
  await page.goto(url + '/?client=desktop');
  await page.locator('#start').click();

  // 还没人确定时：正文只放确定是谁的话，所以正文是空的；原文在「未确认说话人」里（撑满正文位置），
  // 按发言时间先挂在青竹名下「待确认」，和右侧名单、时间轴一致（不是「未分人」）。
  await page.locator('#unassignedRows .speaker-body', { hasText: '开始吧，我先说两句。' }).waitFor({ timeout: 20000 });
  await page.waitForFunction(() => document.querySelector('#unassignedRows .speaker-tag')?.textContent === '青竹 · 待确认', null, { timeout: 5000 });
  assert.deepEqual(await rows(page), [['below', '青竹 · 待确认', '开始吧，我先说两句。']], '没人确定时原文在未确认区，挂在正在说话的人名下');
  assert.equal(await page.locator('#unassignedText').evaluate(el => el.classList.contains('fill')), true, '正文没有确定的话时，未确认区撑满');
  // 注册进度按服务端给的门槛显示（3 秒），不再写死 5 秒。
  await page.locator('#recordSpeakerCards').getByText('已采集 2.1 / 3 秒').waitFor({ timeout: 5000 });

  stage = 1;
  await page.locator('#liveText .speaker-body', { hasText: '预算够吗？' }).waitFor({ timeout: 20000 });
  await page.locator('#unassignedRows .speaker-body', { hasText: '开始吧，我先说两句。' }).waitFor({ timeout: 20000 });
  await page.locator('#unassignedRows .speaker-body', { hasText: '我是新来的。' }).waitFor({ timeout: 20000 });
  await page.waitForTimeout(400);
  const late = await rows(page);
  assert.deepEqual(late.filter(r => r[0] === 'main').map(r => r[2]), ['这个方案可以。', '预算够吗？', '时间有点紧。'], '按开口先后排，不按转写到达先后');
  assert.ok(!late.some(r => r[2] === '这个方案可以，预算够吗？'), '已被分人结果覆盖的原文不再显示');
  assert.deepEqual(late.filter(r => r[0] === 'below').map(r => r[2]), ['开始吧，我先说两句。', '我是新来的。'], '有人注册后，没人认领的原文放到下方；一行原文里已被认领的句子不再出现');

  await page.getByRole('button', { name: '保存', exact: true }).click();
  let saved = null;
  for (let i = 0; i < 80 && !(saved = await record(page)); i++) await page.waitForTimeout(250);
  assert.ok(saved, 'recording saved');
  const lines = saved.transcript.split('\n');
  assert.equal(lines[0], '开始吧，我先说两句。', '没人认领的原文作为不分人的文字保存');
  assert.match(lines[1], /：这个方案可以。$/); assert.match(lines[2], /：预算够吗？$/);
  assert.ok(lines.some(l => /：时间有点紧。$/.test(l)), '分人的结果照常保存');
  // 识别出的文字一个字都不丢：有人认领的段里剩下的句子（多是没注册上的人说的）也保存；已被认领的句子不重复存
  assert.ok(lines.includes('我是新来的。'), '没人认领的句子要保存，不能只在录音时显示');
  assert.equal(lines.filter(l => l.includes('时间有点紧')).length, 1, '已被认领的句子不存第二遍');
  assert.equal(lines.length, 5);
  assert.ok(saved.segments.every(s => !s.raw));
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('meeting transcript flow: passed');
})().catch(error => { console.error(error); process.exit(1); });
