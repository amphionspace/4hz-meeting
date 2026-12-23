// 服务地区：中国大陆 / 海外的 Key 分开保存；切换地区不清另一个地区的 Key；自建服务要填 wss 地址。
const assert = require('assert');
const { chromium } = require('playwright');

(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME_PATH});
  const page = await browser.newPage();
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  const state = page.locator('#stateMeeting'), status = page.locator('#meetingRegionStatus'), saved = page.locator('#meetingKeyStatus');
  async function saveKey(key) {
    await page.locator('#meetingKey').fill(key);
    await page.locator('#meetingKeyForm button[type=submit]').click();
    await saved.filter({hasText: '已保存到本机'}).waitFor();
  }
  try {
    await page.goto(process.env.APP_URL + '/?client=desktop');
    await page.locator('#settingsNav').click();
    await page.locator('#conversationCategory').click();
    await state.filter({hasText: '待配置'}).waitFor();
    assert.strictEqual(await page.locator('#meetingRegion').inputValue(), 'cn');

    await page.locator('#meetingRegion').selectOption('global');
    await status.filter({hasText: '还没有海外的 Key'}).waitFor();
    await saveKey('test-global-key');
    await state.filter({hasText: '已配置 · 海外'}).waitFor();

    await page.locator('#meetingRegion').selectOption('cn');
    await status.filter({hasText: '还没有中国大陆的 Key'}).waitFor();
    await saveKey('test-cn-key');
    await state.filter({hasText: '已配置 · 中国大陆'}).waitFor();

    // 海外的 Key 还在：直接切过去
    await page.locator('#meetingRegion').selectOption('global');
    await status.filter({hasText: '海外的 Key 已保存'}).waitFor();
    await page.getByRole('button', {name: '使用这个地区'}).click();
    await state.filter({hasText: '已配置 · 海外'}).waitFor();

    // 自建服务：地址不对时不保存
    await page.locator('#meetingRegion').selectOption('custom');
    await page.locator('#meetingUrl').fill('https://asr.example.com/x');
    await page.locator('#meetingKey').fill('self-key');
    await page.locator('#meetingKeyForm button[type=submit]').click();
    await saved.filter({hasText: 'wss://'}).waitFor();
    await state.filter({hasText: '已配置 · 海外'}).waitFor();
    assert.deepStrictEqual(errors, []);
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exit(1); });
