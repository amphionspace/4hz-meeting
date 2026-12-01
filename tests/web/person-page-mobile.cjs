const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

// 手机宽度下的人物详情：名字和说明占满一行，按钮排在下面、放不下就换行，不再把名字挤成一字一行、按钮也不超出屏幕。
// 名字很长时同样不超出屏幕。
(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}) });
  const page = await browser.newPage({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
  const errors = []; page.on('pageerror', e => errors.push(e.message));
  await page.goto(url + '/?client=mobile');
  await page.waitForFunction(() => window.peopleMemory?.open);
  for (const name of ['四秒', '一位名字特别特别长的参会人员用来测试换行的情况']) {
    await page.evaluate(async name => {
      const db = await new Promise(r => { const q = indexedDB.open('fourhz-people', 1); q.onupgradeneeded = () => q.result.createObjectStore('people', { keyPath: 'id' }); q.onsuccess = () => r(q.result); });
      const tx = db.transaction('people', 'readwrite'), now = Date.now();
      tx.objectStore('people').put({ id: 'p-mobile', name, created: now, updated: now, base: { name } });
      await new Promise(r => { tx.oncomplete = r; }); db.close();
      await window.peopleMemory.render();
      await window.peopleMemory.open('p-mobile');
    }, name);
    await page.locator('#personName', { hasText: name }).waitFor();
    const box = await page.evaluate(() => {
      const rect = el => el.getBoundingClientRect();
      const buttons = [...document.querySelectorAll('#personPage .person-hero .people-actions button')].filter(b => !b.hidden);
      const title = document.getElementById('personName');
      return { width: rect(title).width, height: rect(title).height, font: parseFloat(getComputedStyle(title).fontSize),
        hero: rect(document.querySelector('#personPage .person-hero')).width,
        right: Math.max(...buttons.map(b => rect(b).right)), viewport: document.documentElement.clientWidth };
    });
    // 原来按钮占满一行，「四秒」被挤成一字一行；长名字也只能在很窄的一栏里折行。
    if (name.length < 5) assert.ok(box.height < box.font * 2, `短名字一行放下：${JSON.stringify(box)}`);
    else assert.ok(box.width > box.hero * 0.6, `长名字按整行宽度折行：${JSON.stringify(box)}`);
    assert.ok(box.right <= box.viewport, `按钮不超出屏幕：${JSON.stringify(box)}`);
  }
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('person page mobile layout: passed');
})().catch(error => { console.error(error); process.exit(1); });
