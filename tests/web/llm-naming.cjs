const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 大模型补认姓名：会议服务没认出名字时，从自我介绍（含口误纠正）认出并即时改名；历史录音可在详情里识别并确认写回。
// 模型回答用固定夹具，校验依据不在原文里的回答会被丢掉。
(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH });
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } }); await page.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
  const asked = [];
  await page.route('**/api/conversation-answer', async route => {
    const body = route.request().postDataJSON();
    asked.push(body);
    const text = JSON.stringify([
      { speaker: '1', name: '王凯', line: 1, heard: '王凯', basis: 'self', confidence: 0.95 },
      // 依据行不是他本人说的：应丢掉。
      { speaker: '2', name: '李雷', line: 1, heard: '李雷', basis: 'self', confidence: 0.95 },
    ]);
    await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ text }) });
  });
  await page.goto(url);
  await page.evaluate(() => {
    document.getElementById('conversationEndpoint').value = 'https://llm.example.com/v1';
    document.getElementById('conversationModel').value = 'test-model';
  });

  // 实时会议：说话人 1 自我介绍并纠正口误，2.5 秒防抖后改名。
  const live = await page.evaluate(async () => {
    const renders = [], notes = [];
    const meeting = new MeetingTranscriber((text, segments) => renders.push({ text, segments }), note => notes.push(note));
    meeting.receive({ type: 'speakers', speakers: [{ id: 'a', enrolled: true }, { id: 'b', enrolled: true }] });
    meeting.receive({ type: 'transcript', speaker: 'a', segment: 1, start: 0, text: '你好，我是王海，哎说错了，是王凯。' });
    meeting.receive({ type: 'transcript', speaker: 'b', segment: 2, start: 1, text: '好的，我们开始吧。' });
    await new Promise(resolve => setTimeout(resolve, 4000));
    meeting.enrollments.set('a', { audio: 'UklGRg==' });
    return { text: renders.at(-1).text, notes, suggested: meeting.suggestedName('a'), people: meeting.people().map(p => ({ label: p.label, name: p.name, source: p.nameEvidence?.source })) };
  });
  // 「听到名字自动改名」默认开：大模型从自我介绍里认出的名字直接换上（原来是默认名）。
  assert.match(live.text, /王凯：你好/);
  assert.equal(live.suggested, '');
  assert.match(live.text, /说话人 2：好的/);
  assert.ok(live.notes.some(n => n.includes('「王凯」')), live.notes.join('\n'));
  assert.deepEqual(live.people, [{ label: '1', name: '王凯', source: 'client_llm' }]);
  assert.equal(asked[0].task, 'extract');

  // 历史录音：详情里点「识别姓名」，确认后写回本地录音，原音不变。
  await page.evaluate(async () => {
    const database = await new Promise((resolve, reject) => { const r = indexedDB.open('fourhz-audio'); r.onsuccess = () => resolve(r.result); r.onerror = () => reject(r.error); });
    const tx = database.transaction('recordings', 'readwrite');
    tx.objectStore('recordings').put({
      id: 'llm-naming-check', name: '姓名识别验收', created: Date.now(), duration: 2000,
      audio: new Blob(['audio'], { type: 'audio/webm' }), transcriptStatus: '转写完成',
      segments: [
        { id: 0, text: '你好，我是王海，哎说错了，是王凯。', speaker: '1', final: true },
        { id: 1, text: '好的，我们开始吧。', speaker: '2', final: true },
      ],
      turns: [], speakers: { 1: { personId: null, from: {} }, 2: { personId: null, from: {} } },
    });
    await new Promise((resolve, reject) => { tx.oncomplete = resolve; tx.onerror = () => reject(tx.error); });
    database.close();
  });
  await page.reload();
  await page.evaluate(() => {
    document.getElementById('conversationEndpoint').value = 'https://llm.example.com/v1';
    document.getElementById('conversationModel').value = 'test-model';
  });
  await page.locator('#historyNav').click();
  await page.locator('.memory-meeting-head').filter({hasText: '姓名识别验收'}).click();
  await page.getByRole('button', { name: '识别姓名' }).click();
  await page.getByText('说话人 1 → 王凯').waitFor();
  assert.equal(await page.getByText('说话人 2 → 李雷').count(), 0);
  await page.getByRole('button', { name: '采用所选' }).click();
  await page.getByText('已更新 1 位说话人的名字。').waitFor();
  assert.deepEqual(await page.locator('#detailTranscript .speaker-tag').allTextContents(), ['王凯', '说话人 2']);
  const stored = await page.evaluate(async () => {
    const database = await new Promise(resolve => { const r = indexedDB.open('fourhz-audio'); r.onsuccess = () => resolve(r.result); });
    return await new Promise(resolve => { const r = database.transaction('recordings').objectStore('recordings').get('llm-naming-check'); r.onsuccess = () => resolve(r.result); });
  });
  assert.equal(stored.speakers[1].from.name, '王凯');
  assert.equal(stored.speakers[1].from.nameEvidence.source, 'client_llm');
  assert.equal(stored.segments[0].text, '你好，我是王海，哎说错了，是王凯。');
  assert.ok(stored.audio);
  await browser.close();
  console.log('llm speaker naming: passed');
})().catch(error => {
  console.error(error);
  process.exit(1);
});
