const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';
const launch = () => chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });

// 全天录音（docs/all-day-recording.md）：边录边存、意外中断后恢复、正在录的草稿不被误恢复、放弃时删草稿、
// 多人会议转写断开后自动重连且同一个人仍是同一编号、一直连不上时如实写明。
async function db(page, stores) {
  return page.evaluate(async stores => {
    const database = await new Promise((resolve, reject) => { const r = indexedDB.open('fourhz-audio'); r.onsuccess = () => resolve(r.result); r.onerror = () => reject(r.error); });
    const out = {};
    for (const name of stores) out[name] = await new Promise(resolve => { const r = database.transaction(name).objectStore(name).getAll(); r.onsuccess = () => resolve(r.result.map(x => ({ ...x, audioSize: x.audio?.size ?? null, audio: undefined }))); });
    database.close();
    return out;
  }, stores);
}
async function open(context, { transcribe = false, service = null } = {}) {
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(({ transcribe, service }) => {
    window.fourhzDraftInterval = 1000;
    localStorage.setItem('fourhz-transcribe-default', String(transcribe));
  }, { transcribe, service });
  await page.route('**/api/background-upload', route => route.fulfill({ status: 503 }));
  await page.goto(url + '/?client=desktop');
  return { page, errors };
}
const start = async page => { await page.locator('#start').click(); await page.waitForFunction(() => document.body.classList.contains('recording')); };
const save = page => page.getByRole('button', { name: '保存', exact: true }).click();

(async () => {
  const browser = await launch();

  // 1. 边录边存：每个间隔写一块，结束时拼成完整录音（id 沿用草稿的），草稿删掉。
  {
    const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } }); await context.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
    const { page, errors } = await open(context);
    await start(page);
    await page.waitForTimeout(3500);
    const mid = await db(page, ['drafts', 'draftChunks']);
    assert.equal(mid.drafts.length, 1);
    assert.ok(mid.draftChunks.length >= 2, `chunks while recording: ${mid.draftChunks.length}`);
    assert.ok(mid.drafts[0].duration >= 1000);
    await save(page);
    await page.getByText(/录音已保存/).first().waitFor();
    const after = await db(page, ['drafts', 'draftChunks', 'recordings']);
    assert.equal(after.drafts.length, 0);
    assert.equal(after.draftChunks.length, 0);
    assert.equal(after.recordings.length, 1);
    assert.equal(after.recordings[0].id, mid.drafts[0].id);
    const total = mid.draftChunks.reduce((n, c) => n + c.audioSize, 0);
    assert.ok(after.recordings[0].audioSize >= total, `saved ${after.recordings[0].audioSize} < drafted ${total}`);
    // 拼出来的音频能完整解码播放。
    const playable = await page.evaluate(async () => {
      const database = await new Promise(resolve => { const r = indexedDB.open('fourhz-audio'); r.onsuccess = () => resolve(r.result); });
      const item = await new Promise(resolve => { const r = database.transaction('recordings').objectStore('recordings').getAll(); r.onsuccess = () => resolve(r.result[0]); });
      const buffer = await new AudioContext().decodeAudioData(await item.audio.arrayBuffer());
      return buffer.duration;
    });
    assert.ok(playable > 2.5, `decoded duration ${playable}`);
    assert.deepEqual(errors, []);
    await context.close();
  }

  // 2. 意外中断：录到一半直接关掉页面（不走离开确认），再打开时自动恢复；3. 正在录的草稿不会被另一个页面误恢复。
  {
    const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } }); await context.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
    const { page } = await open(context);
    await page.locator('#recordName').fill('周三全天');
    await start(page);
    await page.waitForTimeout(3500);
    const other = await open(context);
    await other.page.waitForTimeout(800);
    const during = await db(other.page, ['drafts', 'recordings']);
    assert.equal(during.drafts.length, 1, 'active draft must stay a draft');
    assert.equal(during.recordings.length, 0, 'active draft must not be recovered');
    await other.page.close();
    await page.close({ runBeforeUnload: false });
    const again = await open(context);
    await again.page.getByText(/上次录音意外中断，已恢复约 \d+ 分钟/).waitFor();
    const restored = await db(again.page, ['drafts', 'draftChunks', 'recordings']);
    assert.equal(restored.drafts.length, 0);
    assert.equal(restored.draftChunks.length, 0);
    assert.equal(restored.recordings.length, 1);
    const item = restored.recordings[0];
    assert.equal(item.name, '周三全天（已恢复）');
    assert.ok(item.audioSize > 0);
    assert.ok(item.duration >= 2000, `duration ${item.duration}`);
    assert.match(item.transcriptStatus, /录音意外中断，已恢复到 0 分 \d+ 秒/);
    // 从「记忆」页打开恢复出来的录音。
    await again.page.locator('#historyNav').click();
    await again.page.locator('button', { hasText: '周三全天（已恢复）' }).first().click();
    await again.page.locator('#detailStatus').getByText(/录音意外中断/).waitFor();
    assert.deepEqual(again.errors, []);
    await context.close();
  }

  // 4. 放弃本次录音：草稿一起删掉，下次打开不会恢复。
  {
    const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } }); await context.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
    const { page, errors } = await open(context);
    await start(page);
    await page.waitForTimeout(2200);
    await page.locator('#discard').click();
    await page.locator('#confirmButton').click();
    await page.getByText('本次录音未保存。').waitFor();
    await page.waitForTimeout(300);
    const left = await db(page, ['drafts', 'draftChunks', 'recordings']);
    assert.deepEqual([left.drafts.length, left.draftChunks.length, left.recordings.length], [0, 0, 0]);
    assert.deepEqual(errors, []);
    await context.close();
  }

  // 5. 多人会议转写断开后自动重连：第一个会话发到第 25 块音频时失败；新会话带上本场之前注册好的人，认出后仍是「说话人 1」，
  //    时间按整场录音排，会后只存一个人物，详情里写明断开过。
  //    6. 新会话一直开不起来：录音照常，结束后如实写明最后一段没有文字。
  for (const scenario of ['reconnect', 'never']) {
    const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } }); await context.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
    const wavSeconds = 8, wav = Buffer.alloc(44 + wavSeconds * 32000).toString('base64');
    const log = { starts: [], chunks: {}, stops: [], aborts: [] };
    let sessions = 0;
    await context.route('**/api/speaker-stream', async route => {
      const body = route.request().postDataJSON();
      const reply = (json, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(json) });
      const s = body.session;
      if (body.action === 'start') {
        log.starts.push(body.known.map(k => k.id));
        if (scenario === 'never' && sessions >= 1) return reply({ error: 'down' }, 502);
        // 第一次重开也失败：断开约 7 秒，积压 70 块以上，补发时队列很长也不能被当成卡住。
        if (scenario === 'reconnect' && sessions === 1 && !log.failedOnce) { log.failedOnce = true; return reply({ error: 'down' }, 502); }
        sessions++; return reply({ session: `s${sessions}`, llm: 'ok' });
      }
      if (body.action === 'hotwords') return reply({ ok: true });
      if (body.action === 'chunk') {
        log.chunks[s] = (log.chunks[s] || 0) + 1;
        if (s === 's1' && log.chunks[s] > 25) return reply({ error: 'gone' }, 404);
        // 服务端待发队列满时会拒收单块：偶发拒收不算断开，稍后重发同一块。
        if (s === 's2' && log.chunks[s] % 9 === 0 && !log[`busy${log.chunks[s]}`]) { log[`busy${log.chunks[s]}`] = true; log.chunks[s]--; return reply({ error: 'busy' }, 400); }
        return reply({ ok: true });
      }
      if (body.action === 'stop') { log.stops.push(s); return reply({ ok: true }); }
      if (body.action === 'abort') { log.aborts.push(s); return reply({ ok: true }); }
      if (body.action === 'poll') {
        const sent = log.chunks[s] || 0, events = [];
        if (s === 's1' && sent >= 5 && !log.s1) {
          log.s1 = true;
          events.push({ type: 'speakers', speakers: [{ id: 'spk_a', enrolled: true }] },
            { type: 'enrollment', speaker: 'spk_a', audio: wav, speech: wavSeconds },
            { type: 'transcript', speaker: 'spk_a', segment: 1, start: 0.2, end: 0.4, text: '断线前说的第一句。' });
        }
        if (s === 's2' && sent >= 3 && !log.s2) {
          log.s2 = true;
          events.push({ type: 'speakers', speakers: [{ id: 'spk_b', enrolled: true, known: { id: 'spk_a', match: 'matched' } }] },
            { type: 'enrollment', speaker: 'spk_b', audio: wav, speech: wavSeconds },
            { type: 'transcript', speaker: 'spk_b', segment: 1, start: 0.1, end: 0.3, text: '重连之后接着说。' });
        }
        const finished = log.stops.includes(s);
        if (finished && s === 's2') events.push({ type: 'done' });
        return reply({ events, finished });
      }
      return reply({ error: 'unknown' }, 400);
    });
    const { page, errors } = await open(context, { transcribe: true, service: 'meeting' });
    const messages = [];
    await page.exposeFunction('noteMessage', text => messages.push(text));
    await page.evaluate(() => new MutationObserver(() => window.noteMessage(document.getElementById('message').textContent)).observe(document.getElementById('message'), { childList: true, characterData: true, subtree: true }));
    await start(page);
    await page.getByText('断线前说的第一句。').waitFor();
    await page.waitForFunction(() => /转写连接中断，正在重新连接/.test(document.getElementById('message').textContent), null, { timeout: 15000 });
    if (scenario === 'reconnect') {
      await page.getByText('重连之后接着说。').waitFor({ timeout: 30000 });
      // 补发完积压后仍连着，没有再断开。
      await page.waitForFunction(() => transcriber && transcriber.connected && transcriber.outbox.length < 5, null, { timeout: 30000 });
      await page.waitForTimeout(2000);
      assert.equal(await page.evaluate(() => transcriber.gaps), 1, 'no further disconnects after catching up');
      assert.equal(log.starts.length, 3, `starts: ${log.starts.length}`);
      assert.deepEqual(log.starts[2], ['spk_a'], 'new session carries this meeting\'s earlier speaker');
      // 断开的旧会话直接丢弃（abort），立即释放本机的会话名额，不再等它收尾。
      assert.ok(log.aborts.includes('s1'), 'old session is aborted');
      const rows = await page.locator('#liveText .speaker-tag').allTextContents();
      assert.ok(rows.every(t => t === '说话人 1'), `live labels: ${rows}`);
      const order = await page.locator('#liveText').innerText();
      assert.ok(order.indexOf('断线前说的第一句') < order.indexOf('重连之后接着说'), order);
      assert.ok(messages.some(m => /转写已恢复/.test(m)), messages.join('\n'));
    } else {
      await page.waitForTimeout(3000);
      assert.equal(log.starts.length >= 2, true, 'keeps retrying');
    }
    await save(page);
    await page.waitForFunction(() => document.getElementById('message').textContent.includes('录音已保存'));
    let saved;
    for (let i = 0; i < 40; i++) {
      saved = (await db(page, ['recordings'])).recordings[0];
      if (saved && !/收尾/.test(saved.transcriptStatus)) break;
      await page.waitForTimeout(250);
    }
    const speakers = [...new Set(saved.segments.map(s => s.speaker))];
    if (scenario === 'reconnect') {
      assert.match(saved.transcriptStatus, /^转写完成；转写中途断开 1 次，已自动接上；/);
      assert.deepEqual(speakers, ['1']);
      assert.deepEqual(saved.segments.map(s => s.text), ['断线前说的第一句。', '重连之后接着说。']);
      await page.waitForFunction(async () => (await window.peopleMemory.all()).length === 1, null, { timeout: 10000 });
      const people = await page.evaluate(async () => (await window.peopleMemory.all()).length);
      assert.equal(people, 1, 'one person across sessions');
    } else {
      assert.match(saved.transcriptStatus, /结束时仍在重新连接，最后一段没有文字/);
      assert.deepEqual(saved.segments.map(s => s.text), ['断线前说的第一句。']);
    }
    assert.deepEqual(errors, []);
    await context.close();
  }

  await browser.close();
  console.log('all-day recording: drafts, crash recovery, discard, meeting reconnect: passed');
})().catch(error => { console.error(error); process.exit(1); });
