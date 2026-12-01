const { chromium } = require('playwright');
const assert = require('node:assert/strict');

// 手机上的系统返回键 / 返回手势：从录音详情返回记忆列表，不离开网页；点页面上的「返回」后不残留多余的历史，
// 一级页面再按返回才离开。
(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}) });
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  const errors = []; page.on('pageerror', e => errors.push(e.message));
  const url = (process.env.APP_URL || 'http://127.0.0.1:18765') + '/?client=mobile';
  await page.goto(url);
  await page.evaluate(async () => {
    const db = await new Promise((ok, no) => { const r = indexedDB.open('fourhz-audio'); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
    const tx = db.transaction('recordings', 'readwrite');
    tx.objectStore('recordings').put({ id: 'back-test', name: '返回测试', created: Date.now(), duration: 1000, audio: new Blob([new Uint8Array(44)], { type: 'audio/wav' }),
      transcript: '第一句。', segments: [{ id: 0, text: '第一句。', speaker: 'A', final: true }], transcriptStatus: '转写完成' });
    await new Promise((ok, no) => { tx.oncomplete = ok; tx.onerror = no; });
    db.close();
  });
  await page.reload();
  const pageName = () => page.evaluate(() => document.body.dataset.page);
  const startLength = await page.evaluate(() => history.length);

  // 1. 进入详情 → 系统返回 → 回到记忆列表，仍在本网页
  await page.locator('#historyNav').click();
  await page.getByRole('button', { name: /查看/ }).first().click();
  await page.waitForFunction(() => document.body.dataset.page === 'detail');
  await page.goBack();
  await page.waitForFunction(() => document.body.dataset.page === 'history', null, { timeout: 3000 });
  assert.match(page.url(), /client=mobile/, '系统返回没有离开网页');

  // 2. 再进详情 → 点页面上的「返回」 → 历史里不残留那一条
  await page.getByRole('button', { name: /查看/ }).first().click();
  await page.waitForFunction(() => document.body.dataset.page === 'detail');
  await page.locator('#back').click();
  await page.waitForFunction(() => document.body.dataset.page === 'history');
  await page.waitForTimeout(300);
  assert.equal(await pageName(), 'history', '历史退掉那一条时页面不跳走');
  assert.equal(await page.evaluate(() => history.length), startLength + 1, '只多过一条子页面历史（已退回，浏览器保留可前进的那条）');
  assert.equal(await page.evaluate(() => history.state?.fourhzSub || null), null, '当前历史项不是子页面');

  assert.deepEqual(errors, []);
  await browser.close();
  console.log('back navigation: passed');
})().catch(error => { console.error(error); process.exit(1); });
