const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 会议服务开了不分人的普通识别（ready.plain_transcript）时，MOSS 的文字不再显示（中文会议里它会把短声、噪声写成英文）：
// 录音时每段显示普通识别的原文（标「未分人」），已注册的人另有按人转写，两者分开成行；原文只显示、不保存，
// 录音记录（会议纪要、人物记忆都从这里读）只有分人的结果。
// 主流程：中间结果、整段结果替换中间结果、按人转写并列。异常：某段普通识别失败 → 这段退回 MOSS 的文字；
// 服务没开普通识别 → 和原来一样显示 MOSS 的文字。
async function record(page) {
  return page.evaluate(async () => {
    const db = await new Promise(r => { const q = indexedDB.open('fourhz-audio'); q.onsuccess = () => r(q.result); });
    const all = await new Promise(r => { const q = db.transaction('recordings').objectStore('recordings').getAll(); q.onsuccess = () => r(q.result); });
    db.close();
    return all[0] ? { transcript: all[0].transcript, segments: all[0].segments } : null;
  });
}

// 正文只放已分配说话人的对话；还没确认是谁说的（未分人原文、现场语音）在正文下方的「未确认说话人」区（region: below）。
const rows = page => page.locator('#liveText .speaker-row, #unassignedRows .speaker-row').evaluateAll(list => list.map(row => ({
  tag: row.querySelector('.speaker-tag')?.hidden ? '' : row.querySelector('.speaker-tag')?.textContent || '',
  text: row.querySelector('.speaker-body')?.textContent || '', raw: row.dataset.raw === 'true', final: row.dataset.final === 'true',
  region: row.closest('#unassignedRows') ? 'below' : 'main',
})));

async function run(browser, plain) {
  const context = await browser.newContext({ permissions: ['microphone'], viewport: { width: 1280, height: 900 } }); await context.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
  const stops = [];
  let polled = 0, release = null;
  const step = new Promise(resolve => { release = resolve; });
  await context.route('**/api/speaker-stream', async route => {
    const body = route.request().postDataJSON();
    const reply = json => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(json) });
    if (body.action === 'start') return reply({ session: 's1', llm: 'ok' });
    if (['chunk', 'hotwords', 'abort'].includes(body.action)) return reply({ ok: true });
    if (body.action === 'stop') { stops.push(body.session); return reply({ ok: true }); }
    if (body.action === 'poll') {
      const n = ++polled, events = [];
      if (n === 1) {
        events.push({ type: 'ready', session_id: 'a1b2c3', sample_rate: 16000, ...(plain ? { plain_transcript: true } : {}) },
          { type: 'speakers', speakers: [{ id: 'spk_a', enrolled: true }] },
          { type: 'partial', segment: 'seg-1', text: 'Thank you.' });
        if (plain) events.push({ type: 'plain_transcript_partial', segment: 'seg-1', start: 1, end: 1.8, text: '哦，对' });
      }
      if (n === 2) await step;
      if (n === 2) {
        events.push({ type: 'segment', segment: 'seg-1', start: 1, end: 3, turns: [
          { start: 1.1, end: 1.5, speaker: 'spk_a', text: 'Yeah.', note: 'short' },
          { start: 2.0, end: 2.4, speaker: null, text: 'Alright.', note: 'short' }] });
        if (plain) events.push({ type: 'plain_transcript_partial', segment: 'seg-1', start: 1, end: 2.5, text: '哦，对，对' },
          { type: 'plain_transcript', segment: 'seg-1', start: 1, end: 3, text: '哦，对，对，对。' },
          // 迟到的中间结果不顶掉整段结果
          { type: 'plain_transcript_partial', segment: 'seg-1', start: 1, end: 2.8, text: '哦' });
        events.push({ type: 'transcript', speaker: 'spk_a', segment: 'seg-1', start: 1, end: 3, text: '哦，我同意啊，同意。' },
          { type: 'segment', segment: 'seg-2', start: 4, end: 5, turns: [{ start: 4.1, end: 4.9, speaker: null, text: '有点慢。', note: 'short' }] });
        if (plain) events.push({ type: 'plain_transcript_failure', segment: 'seg-2', start: 4, end: 5, code: 'plain_asr_request_failed', reasons: ['ConnectError'] });
        // 最后一个是合并说话人：之后重画的转写区仍要有原文那几行
        events.push({ type: 'speaker_merge', from_speaker: 'spk_x', into_speaker: 'spk_a', basis: 'provider_acoustic_cluster_merge' });
      }
      const finished = stops.length > 0;
      if (finished) events.push({ type: 'done' });
      return reply({ events, finished });
    }
    return route.fulfill({ status: 400, body: '{}' });
  });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.addInitScript(() => { localStorage.setItem('fourhz-transcribe-default', 'true'); });
  await page.route('**/api/background-upload', route => route.fulfill({ status: 503 }));
  await page.goto(url + '/?client=desktop');
  await page.locator('#start').click();

  const live = plain ? '哦，对' : 'Thank you.';
  await page.locator('#liveText .speaker-body, #unassignedRows .speaker-body', { hasText: live }).first().waitFor({ timeout: 20000 });
  const early = await rows(page);
  release();
  await page.locator('#liveText .speaker-body, #unassignedRows .speaker-body', { hasText: '有点慢。' }).first().waitFor({ timeout: 20000 });
  await page.waitForTimeout(500);
  const late = await rows(page);
  const words = await page.locator('#recordWordCount').textContent();
  await page.getByRole('button', { name: '保存', exact: true }).click();
  let saved = null;
  for (let i = 0; i < 80 && !(saved = await record(page)); i++) await page.waitForTimeout(250);
  assert.ok(saved, 'recording saved');
  assert.deepEqual(errors, []);
  await context.close();
  return { early, late, saved, words };
}

(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}), args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });

  const on = await run(browser, true);
  assert.deepEqual(on.early.map(r => [r.tag, r.text, r.raw, r.final]), [['未分人', '哦，对', true, false]], 'MOSS 的中间结果不显示，显示普通识别的');
  assert.deepEqual(on.early.map(r => r.region), ['below'], '未分人原文在正文下方单独显示');
  assert.deepEqual(on.late.map(r => [r.tag, r.text, r.raw, r.region]), [
    ['说话人 1', '哦，我同意啊，同意。', false, 'main'],
    ['未分人', '哦，对，对，对。', true, 'below'],
    ['现场语音', '有点慢。', false, 'below'],  // 普通识别失败的段：退回 MOSS 的文字（和原来一样）
  ]);
  assert.ok(on.late.every(r => r.final));
  // 实时总结和字数读同一份：只算分人的结果（哦我同意啊同意 7 + 有点慢 3），不算原文
  assert.equal(on.words, '共 10 字（不含标点）');
  // 录音时显示在「未分人」里的原文，保存时也要有（看到什么就存什么，识别出的文字不丢）；MOSS 编的英文不进记录
  assert.ok(on.saved.transcript.includes('哦，我同意啊，同意。') && on.saved.transcript.includes('有点慢。') && on.saved.transcript.includes('哦，对，对，对。'), on.saved.transcript);
  assert.ok(!/[A-Za-z]{3}/.test(on.saved.transcript), '没有 MOSS 编的英文');
  assert.deepEqual(on.saved.segments.map(s => [s.text, !!s.raw, !!s.speaker]).sort(),
    [['哦，对，对，对。', false, false], ['哦，我同意啊，同意。', false, true], ['有点慢。', false, false]].sort());

  const off = await run(browser, false);
  assert.deepEqual(off.early.map(r => r.text), ['Thank you.'], '服务没开普通识别：照旧显示 MOSS 的中间结果');
  assert.match(off.saved.transcript, /Yeah\./);
  assert.ok(off.late.every(r => !r.raw));

  await browser.close();
  console.log('meeting plain transcript: passed');
})().catch(error => { console.error(error); process.exit(1); });
