// 设备管理是可选功能：默认值见 DEFAULT_ON（与 web/core/client-profile.js 一致）；壳注入 window.fourhzDevices 时按注入的显示或隐藏入口。
const DEFAULT_ON = false;
const assert = require('assert');
const { chromium } = require('playwright');

(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME_PATH});
  try {
    for (const asked of [undefined, false, true]) {
      const on = asked ?? DEFAULT_ON;
      const page = await browser.newPage();
      if (asked !== undefined) await page.addInitScript(value => { window.fourhzDevices = value; }, asked);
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
