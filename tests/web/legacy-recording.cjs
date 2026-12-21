const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 「人物识别」下线前存下的录音：带 speakers[编号].personId / from.name、speakerEvidence、voiceprints。
// 照常打开、显示旧名字、合并标签和逐句改归属都不报错。
(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH });
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  await page.addInitScript(() => { try { localStorage.setItem('fourhz-poetic-speaker-names', 'false'); } catch {} });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.goto(url);
  await page.evaluate(async () => {
    const database = await new Promise((resolve, reject) => {
      const request = indexedDB.open('fourhz-audio');
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
    const transaction = database.transaction('recordings', 'readwrite');
    transaction.objectStore('recordings').put({
      id: 'legacy-people-check', name: '旧版人物录音', created: Date.now(), duration: 3000,
      audio: new Blob(['audio'], { type: 'audio/webm' }), transcriptStatus: '转写完成',
      segments: [
        { id: 0, text: '我是王五。', speaker: 'S1', final: true },
        { id: 1, text: '好的。', speaker: 'S2', final: true },
        { id: 2, text: '那我们开始。', speaker: 'S1', final: true },
      ],
      turns: [{ speaker: 'S1', start: 0, end: 1 }, { speaker: 'S2', start: 1, end: 2 }],
      speakers: { S1: { personId: 'p-wang5', from: { name: '王五', nameEvidence: { evidence: '我是王五。' } } }, S2: { personId: null, from: {} } },
      speakerEvidence: [{ speaker: 'S1', label: 'S1', knownId: 'p-wang5' }],
      voiceprints: [{ id: 'S1', voiceprint: { id: 'v1', similarity: 0.7 } }],
    });
    await new Promise((resolve, reject) => {
      transaction.oncomplete = resolve;
      transaction.onerror = () => reject(transaction.error);
    });
    database.close();
  });
  await page.reload();
  await page.locator('#historyNav').click();
  await page.locator('#all .item').filter({ hasText: '旧版人物录音' }).locator('.open').click();
  await page.locator('#detail').waitFor();
  const tags = page.locator('#detailTranscript .speaker-tag');
  await tags.first().waitFor();
  assert.deepEqual(await tags.allTextContents(), ['王五', '说话人 S2', '王五']);

  await page.getByRole('button', { name: '合并标签' }).click();
  const rows = page.locator('.detail-speaker-merge');
  await rows.first().waitFor();
  await rows.nth(1).locator('select').selectOption('S1');
  await rows.nth(1).getByRole('button', { name: '合并' }).click();
  await page.locator('#confirmButton').click();
  await page.getByText('已将「说话人 S2」合并到「王五」。').waitFor();
  assert.deepEqual(await tags.allTextContents(), ['王五', '王五', '王五']);
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('legacy recording: passed');
})().catch(error => {
  console.error(error);
  process.exit(1);
});
