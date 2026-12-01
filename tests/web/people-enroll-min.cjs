const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 注册门槛跟随会议服务（ready.reference_ready_seconds），客户端不写死：
// 1. 从没连上过会议服务时按 2 秒（服务端 2026-11-24 起的值）：4 秒、2.5 秒注册音频的人开会时作为已知的人发出，
//    1.5 秒的不发（有一位不合格，服务端会整批拒收）。
// 2. 会上服务端给 5 秒：注册进度按 5 秒显示；之后开会 4 秒的人也不再发，刷新页面后仍按 5 秒。
(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } });
  const starts = []; let polled = false;
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') { starts.push((body.known || []).map(p => p.id)); return reply({ session: 's1', llm: 'ok' }); }
    if (body.action === 'poll') {
      const events = polled ? [] : [{ type: 'ready', session_id: 'a1', sample_rate: 16000, reference_ready_seconds: 5 },
        { type: 'speakers', speakers: [{ id: 'spk_a', enrolled: false, progress: 4.2 }] }];
      polled = true;
      return reply({ events, finished: false });
    }
    return reply({ ok: true });
  });
  const page = await context.newPage();
  const errors = []; page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => { localStorage.setItem('fourhz-transcribe-default', 'true'); });
  await page.route('**/api/background-upload', route => route.fulfill({ status: 503 }));
  await page.goto(url + '/?client=desktop');
  await page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-people', 1); q.onupgradeneeded = () => q.result.createObjectStore('people', { keyPath: 'id' }); q.onsuccess = () => r(q.result); });
    const wav = seconds => {
      const n = seconds * 32000, head = new DataView(new ArrayBuffer(44)), text = (o, s) => [...s].forEach((c, i) => head.setUint8(o + i, c.charCodeAt(0)));
      text(0, 'RIFF'); head.setUint32(4, 36 + n, true); text(8, 'WAVE'); text(12, 'fmt '); head.setUint32(16, 16, true); head.setUint16(20, 1, true); head.setUint16(22, 1, true);
      head.setUint32(24, 16000, true); head.setUint32(28, 32000, true); head.setUint16(32, 2, true); head.setUint16(34, 16, true); text(36, 'data'); head.setUint32(40, n, true);
      return new Blob([head.buffer, new Uint8Array(n)], { type: 'audio/wav' });
    };
    const tx = db.transaction('people', 'readwrite'), now = Date.now();
    for (const [id, name, seconds] of [['p-four', '四秒', 4], ['p-mid', '两秒半', 2.5], ['p-short', '一秒半', 1.5]]) {
      const audio = wav(seconds);
      tx.objectStore('people').put({ id, name, speech: seconds, audio, created: now, updated: now, base: { name, audio, speech: seconds } });
    }
    await new Promise(r => { tx.oncomplete = r; });
    db.close();
  });
  await page.reload();
  await page.waitForFunction(() => window.peopleMemory?.knownSpeakers);
  const known = () => page.evaluate(async () => (await window.peopleMemory.knownSpeakers()).map(p => p.id).sort());
  assert.deepEqual(await known(), ['p-four', 'p-mid'], '没连过服务：按 2 秒，4 秒、2.5 秒的人发出去，1.5 秒的人不发');

  await page.locator('#start').click();
  await page.locator('#recordSpeakerCards').getByText('已采集 4.2 / 5 秒').waitFor({ timeout: 20000 });
  assert.deepEqual(starts.map(ids => ids.sort()), [['p-four', 'p-mid']], '开会时按当时记下的门槛筛人');
  assert.deepEqual(await known(), [], '服务端给了 5 秒：4 秒的人不再发');
  await page.reload();
  await page.waitForFunction(() => window.peopleMemory?.knownSpeakers);
  assert.deepEqual(await known(), [], '刷新后仍按服务端上次给的 5 秒');
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('people enrollment minimum: passed');
})().catch(error => { console.error(error); process.exit(1); });
