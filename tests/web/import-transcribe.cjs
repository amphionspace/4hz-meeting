const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 导入音频：开着「实时转写」时，导入的文件按原速走一遍多人会议转写（和麦克风录音同一条链路），播完自动保存；
// 关掉「实时转写」时只保存原音频。
function wav(seconds, rate = 16000) {
  const n = seconds * rate, buf = Buffer.alloc(44 + n * 2);
  buf.write('RIFF', 0); buf.writeUInt32LE(36 + n * 2, 4); buf.write('WAVEfmt ', 8); buf.writeUInt32LE(16, 16);
  buf.writeUInt16LE(1, 20); buf.writeUInt16LE(1, 22); buf.writeUInt32LE(rate, 24); buf.writeUInt32LE(rate * 2, 28);
  buf.writeUInt16LE(2, 32); buf.writeUInt16LE(16, 34); buf.write('data', 36); buf.writeUInt32LE(n * 2, 40);
  for (let i = 0; i < n; i++) buf.writeInt16LE(Math.round(Math.sin(i / rate * 2 * Math.PI * 220) * 8000), 44 + i * 2);
  return buf;
}
async function records(page) {
  return page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-audio'); q.onsuccess = () => r(q.result); });
    const all = await new Promise(r => { const q = db.transaction('recordings').objectStore('recordings').getAll(); q.onsuccess = () => r(q.result); });
    db.close();
    return all.map(x => ({ name: x.name, transcript: x.transcript, duration: x.duration, status: x.transcriptStatus }));
  });
}

(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'] });
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } });
  let chunks = 0, stopped = false, sent = false, micOpened = false;
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') return reply({ session: 's1', llm: 'none' });
    if (body.action === 'chunk') { chunks++; return reply({ ok: true }); }
    if (['hotwords', 'abort'].includes(body.action)) return reply({ ok: true });
    if (body.action === 'stop') { stopped = true; return reply({ ok: true }); }
    if (body.action === 'poll') {
      const events = [];
      if (!sent && chunks > 5) { sent = true; events.push({ type: 'ready', session_id: 'i1', sample_rate: 16000, reference_ready_seconds: 2 },
        { type: 'speakers', speakers: [{ id: 'spk_a', enrolled: true, progress: 3 }] },
        { type: 'transcript', speaker: 'spk_a', segment: 'seg-0', start: 0.2, end: 2.5, text: '导入的录音也能按人出字。' }); }
      if (stopped) events.push({ type: 'done' });
      return reply({ events, finished: stopped });
    }
    return route.fulfill({ status: 400, body: '{}' });
  });
  const page = await context.newPage();
  const errors = []; page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => {
    localStorage.setItem('fourhz-transcribe-default', 'true');
    const open = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    navigator.mediaDevices.getUserMedia = (...a) => { window.__micOpened = true; return open(...a); };
  });
  await page.goto(url + '/?client=desktop');

  // 1. 开着实时转写：确认后按原速转写，播完自动保存。导入入口在「会议」列表头部右侧，开始转写后切回「开始会议」页。
  await page.locator('#historyNav').click();
  const chooser = page.waitForEvent('filechooser');
  await page.locator('#importButton').click();
  await (await chooser).setFiles({ name: '周会录音.wav', mimeType: 'audio/wav', buffer: wav(4) });
  await page.getByRole('button', { name: '开始转写' }).click();
  await page.waitForFunction(() => document.body.classList.contains('importing'), null, { timeout: 10000 });
  assert.equal(await page.locator('#recordState').textContent(), '导入转写中');
  assert.equal(await page.locator('#home').isVisible(), true, '开始转写后回到「开始会议」页');
  await page.waitForFunction(() => /\/ 00:04$/.test(document.querySelector('#timer').textContent), null, { timeout: 3000 }); // 计时显示「进度 / 总时长」
  assert.equal(await page.locator('#pauseRecording').isHidden(), true, '导入时没有暂停');
  assert.equal(await page.locator('#recordName').inputValue(), '周会录音', '录音名默认用文件名');
  await page.locator('#liveText .speaker-body', { hasText: '导入的录音也能按人出字。' }).waitFor({ timeout: 15000 });
  let saved = [];
  for (let i = 0; i < 80 && !(saved = await records(page)).length; i++) await page.waitForTimeout(250);
  assert.equal(saved.length, 1, '播完自动保存');
  assert.equal(saved[0].name, '周会录音');
  assert.match(saved[0].transcript, /导入的录音也能按人出字。/);
  assert.ok(saved[0].duration >= 3500 && saved[0].duration <= 8000, `按原速转写：用时约等于音频长度（${saved[0].duration} ms）`);
  assert.ok(chunks >= 20, `音频按 100 ms 分块推送（${chunks} 块）`);
  assert.equal(await page.evaluate(() => !!window.__micOpened), false, '导入不打开麦克风');
  assert.equal(await page.evaluate(() => document.body.classList.contains('importing')), false);

  // 2. 关掉实时转写：只保存原音频
  await page.locator('#transcribe').evaluate(el => { el.checked = false; el.dispatchEvent(new Event('change', { bubbles: true })); });
  await page.locator('#historyNav').click();
  const chooser2 = page.waitForEvent('filechooser');
  await page.locator('#importButton').click();
  await (await chooser2).setFiles({ name: '只存音频.wav', mimeType: 'audio/wav', buffer: wav(2) });
  for (let i = 0; i < 40 && (saved = await records(page)).length < 2; i++) await page.waitForTimeout(250);
  const plain = saved.find(x => x.name === '只存音频.wav');
  assert.ok(plain, '关掉实时转写时直接保存原音频');
  assert.equal(plain.transcript, '');

  assert.deepEqual(errors, []);
  await browser.close();
  console.log('import transcribe: passed');
})().catch(error => { console.error(error); process.exit(1); });
