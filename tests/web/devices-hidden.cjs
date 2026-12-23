// 设备管理默认关闭：设置里看不到「设备管理」入口；注入 window.fourhzDevices = true 后才出现。
const assert = require('assert');
const { chromium } = require('playwright');

(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME_PATH});
  try {
    for (const on of [false, true]) {
      const page = await browser.newPage();
      if (on) await page.addInitScript(() => { window.fourhzDevices = true; });
      const errors = [];
      page.on('pageerror', error => errors.push(error.message));
      await page.goto(process.env.APP_URL + '/?client=desktop');
      await page.locator('#settingsNav').click();
      await page.locator('#voiceCategory').waitFor();
      assert.strictEqual(await page.locator('#deviceCategory').isVisible(), on, `设备管理入口应${on ? '显示' : '隐藏'}`);
      assert.deepStrictEqual(errors, []);
      await page.close();
    }
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exit(1); });
