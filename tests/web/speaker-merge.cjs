const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROME_PATH,
  });
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  await page.goto(url);
  await page.evaluate(async () => {
    const database = await new Promise((resolve, reject) => {
      const request = indexedDB.open('fourhz-audio');
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
    const transaction = database.transaction('recordings', 'readwrite');
    transaction.objectStore('recordings').put({
      id: 'speaker-merge-check', name: '说话人合并验收', created: Date.now(), duration: 2000,
      audio: new Blob(['audio'], { type: 'audio/webm' }), transcriptStatus: '转写完成',
      segments: [
        { id: 0, text: '第一句', speaker: 'S1', final: true },
        { id: 1, text: '第二句', speaker: 'S2', final: true },
        { id: 2, text: '第三句', speaker: 'S1', final: true },
      ],
      turns: [{ speaker: 'S1', start: 0, end: 1 }, { speaker: 'S2', start: 1, end: 2 }],
      speakers: { S1: { personId: null, from: {} }, S2: { personId: null, from: {} } },
    });
    await new Promise((resolve, reject) => {
      transaction.oncomplete = resolve;
      transaction.onerror = () => reject(transaction.error);
    });
    database.close();
  });
  await page.reload();
  await page.locator('#historyNav').click();
  await page.locator('.memory-meeting-head').filter({hasText: '说话人合并验收'}).click();
  await page.getByRole('button', { name: '合并标签' }).click();
  const rows = page.locator('.detail-speaker-merge');
  await rows.first().waitFor();
  await rows.first().locator('select').selectOption('S2');
  await rows.first().getByRole('button', { name: '合并' }).click();
  await page.locator('#confirmDialog').waitFor({ state: 'visible' });
  await page.locator('#confirmButton').click();
  await page.getByText('已将「说话人 S1」合并到「说话人 S2」。').waitFor();
  assert.deepEqual(await page.locator('#detailTranscript .speaker-tag').allTextContents(), ['说话人 S2', '说话人 S2', '说话人 S2']);
  const stored = await page.evaluate(async () => {
    const database = await new Promise(resolve => {
      const request = indexedDB.open('fourhz-audio');
      request.onsuccess = () => resolve(request.result);
    });
    return await new Promise((resolve, reject) => {
      const request = database.transaction('recordings').objectStore('recordings').get('speaker-merge-check');
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
  });
  assert.deepEqual(stored.segments.map(segment => segment.speaker), ['S2', 'S2', 'S2']);
  assert.ok(stored.audio);
  await browser.close();
  console.log('speaker merge: passed');
})().catch(error => {
  console.error(error);
  process.exit(1);
});
