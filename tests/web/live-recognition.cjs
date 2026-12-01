const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 录音中的认人提示（docs/live-recognition.md）：已认出的人不弹卡片、状态行提示一次、点名字可更正；
// 疑似的人一次只问一位、只问有名字的、问题不变时不重建按钮、不显示相似度。
(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 390, height: 844 } }); await context.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
  const wav = Buffer.alloc(44 + 8 * 32000).toString('base64');
  const answers = [];
  let chunks = 0, polls = 0, stopped = false, sent = false;
  const roster = [
    { id: 'spk_a', enrolled: true, known: { id: 'p-zhang', match: 'matched' }, voiceprint: { id: 'v1', similarity: 0.62 } },
    { id: 'spk_b', enrolled: true, suspect: { id: 'p-li', similarity: 0.41 } },
    { id: 'spk_c', enrolled: true, suspect: { id: 'p-anon', similarity: 0.44 } },
    { id: 'spk_d', enrolled: true, suspect: { id: 'p-wang', similarity: 0.38 } },
  ];
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') return reply({ session: 's1', llm: 'ok' });
    if (body.action === 'chunk') { chunks++; return reply({ ok: true }); }
    if (body.action === 'confirm_known' || body.action === 'reject_known') { answers.push([body.action, body.speaker, body.known]); return reply({ ok: true }); }
    if (body.action === 'stop') { stopped = true; return reply({ ok: true }); }
    if (body.action === 'hotwords') return reply({ ok: true });
    if (body.action === 'poll') {
      polls++;
      const events = [];
      if (chunks >= 3 && polls % 5 === 0) events.push({ type: 'speakers', speakers: roster });
      if (chunks >= 3 && !sent) {
        sent = true;
        events.push({ type: 'speakers', speakers: roster });
        roster.forEach((s, i) => {
          events.push({ type: 'enrollment', speaker: s.id, audio: wav, speech: 8 });
          events.push({ type: 'transcript', speaker: s.id, segment: i + 1, start: i, end: i + 0.5, text: `第${i + 1}个人说的话。` });
        });
      }
      if (stopped) events.push({ type: 'done' });
      return reply({ events, finished: stopped });
    }
    return route.fulfill({ status: 400, body: '{}' });
  });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => { localStorage.setItem('fourhz-transcribe-default', 'true'); });
  await page.goto(url + '/?client=desktop');
  await page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-people', 1); q.onupgradeneeded = () => q.result.createObjectStore('people', { keyPath: 'id' }); q.onsuccess = () => r(q.result); });
    // 开会时只把带 5–30 秒注册音频的人当作已知的人发出去：每人一段 8 秒 16kHz 单声道 wav。
    const n = 8 * 32000, head = new DataView(new ArrayBuffer(44)), text = (o, s) => [...s].forEach((c, i) => head.setUint8(o + i, c.charCodeAt(0)));
    text(0, 'RIFF'); head.setUint32(4, 36 + n, true); text(8, 'WAVE'); text(12, 'fmt '); head.setUint32(16, 16, true); head.setUint16(20, 1, true); head.setUint16(22, 1, true); head.setUint32(24, 16000, true); head.setUint32(28, 32000, true); head.setUint16(32, 2, true); head.setUint16(34, 16, true); text(36, 'data'); head.setUint32(40, n, true);
    const audio = new Blob([head.buffer, new Uint8Array(n)], { type: 'audio/wav' });
    const tx = db.transaction('people', 'readwrite'), now = Date.now();
    for (const [id, name] of [['p-zhang', '张三'], ['p-li', '李四'], ['p-wang', '王凯'], ['p-anon', '']]) tx.objectStore('people').put({ id, name, speech: 8, audio, created: now, updated: now, base: { ...(name ? { name } : {}), audio, speech: 8 } });
    await new Promise(r => { tx.oncomplete = r; });
    db.close();
  });
  await page.reload();
  const messages = [];
  await page.exposeFunction('noteMessage', text => messages.push(text));
  await page.evaluate(() => new MutationObserver(() => window.noteMessage(document.getElementById('message').textContent)).observe(document.getElementById('message'), { childList: true, characterData: true, subtree: true }));
  await page.locator('#start').click();
  await page.getByText('第4个人说的话。').waitFor();

  // 已认出的人：不弹卡片，状态行提示一次。
  const box = page.locator('#meetingSuspects');
  await box.getByText('说话人 2 像是「李四」吗？').waitFor();
  assert.equal(await box.locator(':scope > div').count(), 1, 'one question at a time');
  assert.equal(await box.getByText(/已认出|张三/).count(), 0, 'no card for recognized people');
  assert.ok(messages.some(m => m.includes('认出了「张三」')), messages.join('\n'));
  // 录音中普通提示短暂显示后收起，不长期占位。
  await page.evaluate(() => showMessage('认出了「测试」。'));
  assert.equal(await page.locator('#message').isVisible(), true, 'notice visible while recording');
  // 5 秒后收起，或被后来的提示（如模拟麦克风的音量提醒）替换。
  await page.waitForFunction(() => { const m = document.getElementById('message'); return getComputedStyle(m).display === 'none' || m.textContent !== '认出了「测试」。'; }, null, { timeout: 7000 });
  assert.equal(await page.getByText(/相似度/).count(), 0, 'no similarity numbers');
  await box.getByText('最近一句：「第2个人说的话。」').waitFor();
  // 说话人列表更新但问题没变：按钮不重建。
  await box.getByRole('button', { name: '是', exact: true }).evaluate(b => { b.dataset.mark = 'kept'; });
  const before = polls;
  await page.waitForTimeout(2500);
  assert.ok(polls >= before + 5, 'roster was re-sent');
  assert.equal(await box.locator('button[data-mark="kept"]').count(), 1, 'buttons not rebuilt while the question is unchanged');

  // 「先不管」：换下一位；没名字的疑似（说话人 3）不问；回答后提示消失。
  await box.getByRole('button', { name: '先不管' }).click();
  await box.getByText('说话人 4 像是「王凯」吗？').waitFor();
  await box.getByRole('button', { name: '不是', exact: true }).click();
  await page.waitForFunction(() => document.getElementById('meetingSuspects').hidden);
  assert.deepEqual(answers, [['reject_known', 'spk_d', 'p-wang']]);

  // 点「张三」的发言标签：可以更正「不是张三」。
  await page.locator('#liveText .speaker-tag', { hasText: '张三' }).first().click();
  await page.locator('#speakerRenameHint').getByText(/按声音认出是「张三」/).waitFor();
  await page.getByRole('button', { name: '不是张三' }).click();
  await page.waitForFunction(() => document.getElementById('message').textContent.includes('已更正：会后不会记到「张三」名下'));
  assert.equal(await page.locator('#liveText .speaker-tag', { hasText: '张三' }).count(), 0);
  // 普通说话人的标签：只有改名，没有更正按钮。
  await page.locator('#liveText .speaker-tag', { hasText: '说话人 2' }).first().click();
  assert.equal(await page.locator('#speakerNotKnown').isHidden(), true);
  await page.locator('#speakerRenameCancel').click();

  // 保存后：说话人 1 不写进张三，另存为新人物；「先不管」的说话人 2 带着疑似进人物记忆。
  await page.getByRole('button', { name: '保存', exact: true }).click();
  const savedPerson = () => page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-audio'); q.onsuccess = () => r(q.result); });
    const all = await new Promise(r => { const q = db.transaction('recordings').objectStore('recordings').getAll(); q.onsuccess = () => r(q.result); });
    db.close();
    return all[0]?.speakers?.['2']?.personId || null;
  });
  for (let i = 0; i < 80 && !(await savedPerson()); i++) await page.waitForTimeout(250);
  const result = await page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-audio'); q.onsuccess = () => r(q.result); });
    const rec = await new Promise(r => { const q = db.transaction('recordings').objectStore('recordings').getAll(); q.onsuccess = () => r(q.result[0]); });
    const people = await window.peopleMemory.all();
    const second = people.find(p => p.id === rec.speakers['2'].personId);
    return { first: rec.speakers['1'].personId, suspect: second?.suspect?.id || null };
  });
  assert.notEqual(result.first, 'p-zhang');
  assert.equal(result.suspect, 'p-li');
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('live recognition prompts: passed');
})().catch(error => { console.error(error); process.exit(1); });
