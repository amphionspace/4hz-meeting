const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 带已认识的人开会：服务端确认他们之前（本机中转在音频空隙里分批发出、服务端在后台算声纹），音频若有积压，
// 提示「正在带入已认识的人」，不是「网络较慢」；确认之后再积压，才提示网络较慢。
(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } });
  const state = { stall: true, ack: false, acked: false, polled: 0, known: null };
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') { state.known = (body.known || []).map(p => p.id); return reply({ session: 's1', llm: 'ok' }); }
    if (body.action === 'chunk') { if (state.stall) await new Promise(r => setTimeout(r, 3500)); return reply({ ok: true }); }
    if (body.action === 'poll') {
      const events = state.polled++ ? [] : [{ type: 'ready', session_id: 'a1', sample_rate: 16000, reference_ready_seconds: 2 }];
      if (state.ack && !state.acked) { state.acked = true; events.push({ type: 'known_speakers', accepted: state.known, thresholds: { match: 0.5, suspect: 0.3 } }); }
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
    const n = 4 * 32000, head = new DataView(new ArrayBuffer(44)), text = (o, s) => [...s].forEach((c, i) => head.setUint8(o + i, c.charCodeAt(0)));
    text(0, 'RIFF'); head.setUint32(4, 36 + n, true); text(8, 'WAVE'); text(12, 'fmt '); head.setUint32(16, 16, true); head.setUint16(20, 1, true); head.setUint16(22, 1, true);
    head.setUint32(24, 16000, true); head.setUint32(28, 32000, true); head.setUint16(32, 2, true); head.setUint16(34, 16, true); text(36, 'data'); head.setUint32(40, n, true);
    const audio = new Blob([head.buffer, new Uint8Array(n)], { type: 'audio/wav' }), tx = db.transaction('people', 'readwrite'), now = Date.now();
    tx.objectStore('people').put({ id: 'p-four', name: '四秒', speech: 4, audio, created: now, updated: now, base: { name: '四秒', audio, speech: 4 } });
    await new Promise(r => { tx.oncomplete = r; }); db.close();
  });
  await page.reload();
  await page.waitForFunction(() => window.peopleMemory?.knownSpeakers);
  await page.locator('#start').click();
  // 确认之前：音频积压是在带入已认识的人
  await page.locator('#message', { hasText: '正在带入已认识的人' }).waitFor({ timeout: 20000 });
  assert.deepEqual(state.known, ['p-four']);
  assert.doesNotMatch(await page.locator('#message').innerText(), /网络较慢/);
  // 服务端确认、音频送出去，积压清空
  state.ack = true; state.stall = false;
  await page.waitForFunction(() => transcriber && !transcriber.lagging && transcriber.outboxBytes < 2 * 32000, null, { timeout: 30000 });
  // 确认之后再积压：才是网络慢
  state.stall = true;
  await page.locator('#message', { hasText: '网络较慢' }).waitFor({ timeout: 20000 });
  state.stall = false;
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('meeting known loading notice: passed');
})().catch(error => { console.error(error); process.exit(1); });
