// 英文界面：首页和设置各分类里看得见的文字不含中文；「显示 → 界面语言」选 English 后重新加载并记住，选回简体中文恢复。
const assert = require('assert');
const { chromium } = require('playwright');

const CJK = /[\u4e00-\u9fa5]/;
async function chineseLeft(page) {
  return page.evaluate(re => {
    const pattern = new RegExp(re), out = [];
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const el = node.parentElement, text = node.nodeValue.trim();
      if (!text || !pattern.test(text) || !el || el.closest('option')) continue;
      const style = getComputedStyle(el), box = el.getBoundingClientRect();
      if (style.visibility !== 'hidden' && style.display !== 'none' && box.width > 0 && box.height > 0) out.push(text.slice(0, 60));
    }
    for (const el of document.querySelectorAll('[placeholder],[aria-label],[title]'))
      for (const name of ['placeholder', 'aria-label', 'title']) {
        const value = el.getAttribute(name) || '';
        if (pattern.test(value) && el.getBoundingClientRect().width > 0) out.push(`${name}=${value.slice(0, 60)}`);
      }
    return [...new Set(out)];
  }, CJK.source);
}

(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME_PATH});
  const page = await browser.newPage({viewport: {width: 1280, height: 900}});
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  try {
    await page.goto(process.env.APP_URL + '/?client=desktop');
    assert.strictEqual(await page.evaluate(() => document.documentElement.lang), 'zh-CN');
    await page.locator('#settingsNav').click();
    await page.locator('#displayCategory').click();
    await page.locator('#uiLanguage').selectOption('en');
    await page.waitForLoadState('load');
    await page.waitForFunction(() => document.documentElement.lang === 'en');

    const leftovers = {home: await chineseLeft(page)};
    await page.locator('#settingsNav').click();
    for (const category of ['conversation', 'voice', 'display', 'health']) {
      await page.locator(`#${category}Category`).click();
      await page.waitForTimeout(300);
      leftovers[category] = await chineseLeft(page);
    }
    for (const region of ['global', 'custom', 'cn']) {
      await page.locator('#conversationCategory').click();
      await page.locator('#meetingRegion').selectOption(region);
      leftovers['region-' + region] = await chineseLeft(page);
    }
    const found = Object.entries(leftovers).filter(([, list]) => list.length);
    assert.deepStrictEqual(found, [], '英文界面里还有中文：' + JSON.stringify(found, null, 1));

    await page.locator('#displayCategory').click();
    await page.locator('#uiLanguage').selectOption('zh');
    await page.waitForFunction(() => document.documentElement.lang === 'zh-CN');
    assert.deepStrictEqual(errors, []);
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exit(1); });
