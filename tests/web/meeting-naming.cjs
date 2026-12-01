const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH });
  const page = await browser.newPage(); await page.addInitScript(()=>{try{localStorage.setItem('fourhz-poetic-speaker-names','false');}catch{}});  // 这里按「说话人 N」核对名字，关掉意象名
  await page.goto(url);
  const result = await page.evaluate(() => {
    const renders = [];
    const meeting = new MeetingTranscriber((text, segments) => renders.push({ text, segments }), () => {});
    meeting.receive({ type: 'speakers', speakers: [{ id: 'speaker-a' }] });
    meeting.receive({ type: 'transcript', speaker: 'speaker-a', segment: 1, start: 0, text: '大家好' });
    const before = renders.at(-1).text;
    meeting.receive({ type: 'memory', speaker: 'speaker-a', memory: { name: '李四' } });
    // 已经显示过的名字不自动改：服务端给的名字只作为建议（卡片上「采用」）。
    const kept = renders.at(-1).text, suggested = meeting.suggestedName('speaker-a');
    // 还没显示过的人：服务端先给了名字，就直接用。
    meeting.receive({ type: 'speakers', speakers: [{ id: 'speaker-a' }, { id: 'speaker-b' }] });
    meeting.receive({ type: 'memory', speaker: 'speaker-b', memory: { name: '黄磊' } });
    meeting.receive({ type: 'transcript', speaker: 'speaker-b', segment: 2, start: 1, text: '我是黄磊' });
    return { before, kept, suggested, fresh: renders.at(-1).text, segment: renders.at(-1).segments.at(-1) };
  });
  const renamed = await page.evaluate(() => {
    const original = window.peopleMemory.nameOf;
    window.peopleMemory.nameOf = id => id === 'p-wang5' ? '王五' : '';
    try {
      const renders = [];
      const meeting = new MeetingTranscriber((text, segments) => renders.push({ text, segments }), () => {});
      meeting.receive({ type: 'speakers', speakers: [{ id: 'known-a', enrolled: true, known: { id: 'p-wang5', match: 'matched' } }] });
      meeting.receive({ type: 'memory', speaker: 'known-a', memory: { name: '王五', name_evidence: { evidence: '' } } });
      meeting.receive({ type: 'transcript', speaker: 'known-a', segment: 1, start: 0, text: '改名了，我叫张三' });
      const known = renders.at(-1).text;
      meeting.receive({ type: 'memory', speaker: 'known-a', memory: { name: '张三', name_evidence: { evidence: '改名了，我叫张三' } } });
      return { known, said: renders.at(-1).text };
    } finally { window.peopleMemory.nameOf = original; }
  });
  assert.match(renamed.known, /^王五：/);
  assert.match(renamed.said, /^张三：/);
  assert.match(result.before, /说话人 1/);
  // 「听到名字自动改名」默认开：还在用默认名的人，听到名字直接换上，不再只是建议。
  assert.match(result.kept, /^李四：大家好/);
  assert.equal(result.suggested, '');
  // 关掉自动改名：听到的名字只作为建议；开着时点「撤销」回到默认名，之后不再自动改。
  const manual = await page.evaluate(() => {
    const renders = [];
    window.autoApplyHeardName = () => false;
    const meeting = new MeetingTranscriber((text, segments) => renders.push({ text, segments }), () => {});
    meeting.receive({ type: 'speakers', speakers: [{ id: 'speaker-a' }] });
    meeting.receive({ type: 'transcript', speaker: 'speaker-a', segment: 1, start: 0, text: '大家好' });
    meeting.receive({ type: 'memory', speaker: 'speaker-a', memory: { name: '李四' } });
    const off = { text: renders.at(-1).text, suggested: meeting.suggestedName('speaker-a') };
    window.autoApplyHeardName = () => true;
    const again = new MeetingTranscriber((text, segments) => renders.push({ text, segments }), () => {});
    again.receive({ type: 'speakers', speakers: [{ id: 'speaker-a' }] });
    again.receive({ type: 'transcript', speaker: 'speaker-a', segment: 1, start: 0, text: '大家好' });
    again.receive({ type: 'memory', speaker: 'speaker-a', memory: { name: '李四' } });
    const applied = again.name('speaker-a');
    again.undoAutoName('speaker-a');
    again.receive({ type: 'memory', speaker: 'speaker-a', memory: { name: '李四' } });
    return { off, applied, afterUndo: again.name('speaker-a'), suggestedAfterUndo: again.suggestedName('speaker-a') };
  });
  assert.match(manual.off.text, /^说话人 1：大家好/);
  assert.equal(manual.off.suggested, '李四');
  assert.equal(manual.applied, '李四');
  assert.equal(manual.afterUndo, '', '撤销后回到默认名，不再自动改');
  assert.equal(manual.suggestedAfterUndo, '李四', '撤销后仍可手动「采用」');
  assert.match(result.fresh, /黄磊：我是黄磊/);
  assert.equal(result.segment.speakerName, '黄磊');
  await browser.close();
  console.log('dynamic speaker naming: passed');
})().catch(error => {
  console.error(error);
  process.exit(1);
});
