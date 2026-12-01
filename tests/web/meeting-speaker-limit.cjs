const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 说话人上限（设置里的「说话人人数上限」，默认不限制，这里设为 4 人）：名额满了以后，其他人的话不在本场显示、不保存。
// 本机中转满额后只转发进了名额的人的内容，并发一次 speaker_limit；这里模拟中转的输出，检查页面清掉满额前留下的其他人的文字。
(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 390, height: 844 } });
  let chunks = 0, polls = 0, stopped = false, step = 0;
  const kept = ['spk_a', 'spk_b', 'spk_c', 'spk_d'];
  const roster = kept.map(id => ({ id, enrolled: true }));
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') {
      assert.equal(body.speaker_limit, 4, '会议按设置的人数上限开');
      return reply({ session: 's1', llm: 'ok' });
    }
    if (body.action === 'chunk') { chunks++; return reply({ ok: true }); }
    if (body.action === 'stop') { stopped = true; return reply({ ok: true }); }
    if (body.action === 'hotwords' || body.action === 'abort') return reply({ ok: true });
    if (body.action === 'poll') {
      polls++;
      const events = [];
      if (chunks >= 3 && step === 0) {
        step = 1;
        // 满额前：第五个人（spk_e）还只是候选，他的话先以无署名的形式出现。
        events.push({ type: 'partial', segment: 1, text: '第五个人的实时中间文字' });
        events.push({ type: 'segment', segment: 1, turns: [
          { speaker: null, speaker_candidate: 'spk_e', start: 0, end: 1, text: '第五个人说的第一句' },
          { speaker: null, speaker_candidate: 'spk_a', start: 1, end: 2, text: '甲说的第一句' },
        ] });
      } else if (step === 1) {
        step = 2;
        events.push({ type: 'speakers', speakers: roster });
        kept.forEach((id, i) => events.push({ type: 'transcript', speaker: id, segment: 2 + i, start: 2 + i, end: 2.5 + i, text: `第${i + 1}位说的话。` }));
        events.push({ type: 'speaker_limit', limit: 4, admitted: kept });
      } else if (polls % 5 === 0) {
        events.push({ type: 'speakers', speakers: roster });
      }
      if (stopped) events.push({ type: 'done' });
      return reply({ events, finished: stopped });
    }
    return route.fulfill({ status: 400, body: '{}' });
  });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => { localStorage.setItem('fourhz-transcribe-default', 'true'); localStorage.setItem('fourhz-auto-limit', '4'); });  // 默认不限制，这里测满额过滤，选 4 人
  await page.goto(url + '/?client=mobile');
  const messages = [];
  await page.exposeFunction('noteMessage', text => messages.push(text));
  await page.evaluate(() => new MutationObserver(() => window.noteMessage(document.getElementById('message').textContent)).observe(document.getElementById('message'), { childList: true, characterData: true, subtree: true }));
  await page.locator('#start').click();
  await page.getByText('第4位说的话。').waitFor();
  await page.waitForTimeout(500);
  const live = await page.locator('#liveText').innerText();
  assert.ok(!live.includes('第五个人'), live);
  assert.ok(live.includes('第1位说的话。'), live);
  assert.ok(messages.some(m => m.includes('本场只记录前 4 位说话人')), messages.join('\n'));

  await page.getByRole('button', { name: '保存', exact: true }).click();
  const saved = async () => page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-audio'); q.onsuccess = () => r(q.result); });
    const all = await new Promise(r => { const q = db.transaction('recordings').objectStore('recordings').getAll(); q.onsuccess = () => r(q.result); });
    db.close();
    return all[0] || null;
  });
  let record = null;
  for (let i = 0; i < 80 && !(record = await saved()); i++) await page.waitForTimeout(250);
  assert.ok(record, 'recording saved');
  const stored = JSON.stringify([record.transcript, record.segments, record.turns]);
  assert.ok(!stored.includes('第五个人'), '第五个人的话不保存');
  assert.ok(stored.includes('第4位说的话。'));
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('meeting speaker limit: passed');
})().catch(error => { console.error(error); process.exit(1); });
