const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');

function fakePen() {
  let mode = 0;
  let usb = 1;
  globalThis.penClock = null;
  const device = Object.assign(new EventTarget(), {name: 'AI PEN', id: 'test-pen'});
  const rx = new EventTarget();
  function notify(bytes) {
    rx.value = new DataView(bytes.buffer);
    rx.dispatchEvent(new Event('characteristicvaluechanged'));
  }
  // 模拟在背贴上按键：设备主动上报 0x07。
  globalThis.penPress = next => {
    mode = next;
    notify(penFrame(7, [mode, 1, 0, 3, ...new Array(mode ? 36 : 1).fill(0)]));
  };
  const tx = {
    async writeValueWithoutResponse(frame) {
      const code = frame[2];
      if (code === 0x13) {
        // 按真机 1.2.5：FF + 两字节「整份列表总长」+ 类型。6 条录音超过一个通知（295 字节），拆成 13 首包和 2D 末包，
        // 末包同样带总长；最后 2 字节是校尾。
        const entry = (text, time) => {
          const name = new TextEncoder().encode(text);
          return [name.length, ...name, 0, 0, 0, 0, 0, time, 0, 0, 2, 1, 0, 0, 0, 8, 255, 255];
        };
        const names = ['demo.mp3', ...[1, 2, 3, 4, 5].map(i => `Note_FE3EEFEF363B_2026122117000${i}.mp3`)];
        const content = [code, 0, names.length, ...names.flatMap((n, i) => entry(n, i ? 0 : 1)), 5, 51];
        const total = content.length;
        const head = content.slice(0, 247);
        notify(Uint8Array.of(255, total >> 8, total & 255, ...head));
        notify(Uint8Array.of(255, total >> 8, total & 255, 0x2d, ...content.slice(247)));
        return;
      }
      if (code === 0x84) {
        for (let i = 0; i < 2; i++) {
          notify(Uint8Array.of(255, 255, 255, 0, 0, i, ...new Array(480).fill(i + 1), 0, 0));
        }
        return;
      }
      if (code === 0xb1) return;
      if (code === 0x80) mode = [0, 1, 2, 1][frame[3]];
      if (code === 0xa5) usb = frame[3];
      if (code === 0x91) globalThis.penClock = Array.from(frame.slice(3, 10));
      const replies = {
        // 录音中帧按真机长文件名给 40 字节，比文档的 32 字节长。
        7: [mode, 1, 0, 8, ...new Array(mode ? 36 : 1).fill(0)],
        1: [95], 9: [49, 50, 53], 0x14: new Array(17).fill(0), 0x71: [1, 32, 0, 0, 29, 0, 0],
        0x80: [frame[3], 1, ...new Array(13).fill(0)], 0x87: [0, 1],
        0x73: [usb, 1, 1, 0, 2, 15], 0xa5: [0], 0x91: [1]
      };
      notify(penFrame(code, replies[code]));
    }
  };
  rx.startNotifications = async () => rx;
  device.gatt = {
    async connect() { return this; },
    disconnect() {},
    async getPrimaryService(id) {
      if (id !== 0xfff0) throw new DOMException('', 'NotFoundError');
      return {getCharacteristic: async n => n === 0xfff1 ? tx : rx};
    }
  };
  Object.defineProperty(navigator, 'bluetooth', {value: {
    requestDevice: async () => device, getDevices: async () => [device]
  }});
}

(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME_PATH});
  const page = await browser.newPage({viewport: {width: 390, height: 844}});
  page.setDefaultTimeout(6500);
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.addInitScript(() => { window.fourhzDevices = true; });
  await page.addInitScript(fakePen);
  const panel = page.locator('#devicePanel');
  const click = name => panel.getByRole('button', {name, exact: true}).click();
  async function showDevices() {
    await page.locator('#settingsNav').click();
    await page.locator('#deviceCategory').click();
  }
  try {
    await page.goto(process.env.APP_URL + '/?client=desktop');
    await page.locator('#transcribe').uncheck();
    await showDevices();
    await click('搜索背贴');
    await panel.getByRole('img', {name: '电量 95%'}).waitFor();
    await panel.getByText('固件 1.2.5', {exact: true}).waitFor();
    await panel.getByText('可用 29 GB / 共 32 GB', {exact: true}).waitFor();
    await panel.getByText('已连接', {exact: true}).waitFor();
    await panel.getByText('demo.mp3').waitFor();
    assert.equal(await panel.getByText('待机', {exact: true}).count(), 1);
    assert(await panel.evaluate(el => el.getBoundingClientRect().right <= innerWidth));
    if (process.env.PEN_SCREENSHOT) await page.screenshot({path: process.env.PEN_SCREENSHOT});
    const usb = panel.getByRole('switch', {name: 'USB 传输'});
    // 网页版没有自动取回转写，「按键录音自动转写」只在 App 里出现
    assert.equal(await panel.getByRole('switch', {name: '按键录音自动转写'}).count(), 0);
    const usbIs = on => panel.locator(`.device-switch[aria-label="USB 传输"][aria-checked="${on}"]:not([disabled])`).waitFor();
    await usbIs(true);
    await panel.getByText('插线后，电脑可直接读取背贴录音').waitFor();
    const clock = await page.evaluate(() => globalThis.penClock);
    assert.equal(clock.length, 7);
    assert.equal(clock[0], 0x20);
    await usb.click();
    await usbIs(false);
    await panel.getByText('插线时只充电，电脑读取不到录音').waitFor();
    await usb.click();
    await usbIs(true);
    await click('开始录音');
    await panel.getByText('录音中', {exact: true}).waitFor();
    await panel.getByText('停止录音后可查看和下载录音', {exact: false}).waitFor();
    await click('暂停');
    await panel.getByText('已暂停', {exact: true}).waitFor();
    await click('继续');
    await panel.getByText('录音中', {exact: true}).waitFor();
    // 录音中计时在本地走秒。
    const clockText = () => panel.locator('.device-clock').textContent();
    const first = await clockText();
    await page.waitForTimeout(2200);
    assert.notEqual(await clockText(), first);
    await click('停止录音');
    await panel.getByText('待机', {exact: true}).waitFor();
    // 在背贴上按键开始和停止，页面跟随主动上报。
    await page.evaluate(() => globalThis.penPress(1));
    await panel.getByText('录音中', {exact: true}).waitFor();
    await page.evaluate(() => globalThis.penPress(0));
    await panel.getByText('待机', {exact: true}).waitFor();
    assert.equal(await panel.getByText('背贴录音 6', {exact: true}).count(), 1);
    await panel.getByRole('button', {name: '下载', exact: true}).first().click();
    await panel.getByText('录音已下载', {exact: true}).waitFor();
    await panel.getByText('已下载', {exact: true}).waitFor();
    const download = page.waitForEvent('download');
    await click('保存录音');
    const bytes = await fs.readFile(await (await download).path());
    assert.deepEqual(bytes, Buffer.concat([Buffer.alloc(480, 1), Buffer.alloc(33, 2)]));
    await click('断开连接');
    await click('导入会议');
    await page.getByText(/音频已导入/).first().waitFor();
    await page.reload();
    await showDevices();
    await panel.getByText('我的设备', {exact: true}).waitFor();
    await click('连接');
    await panel.getByText('已连接').waitFor();
    await click('断开连接');
    await click('移除');
    await click('确认移除');
    assert.equal(await panel.getByText('我的设备').count(), 0);
    assert.deepEqual(errors, []);
  } catch (error) {
    console.error(errors, await page.locator('body').innerText());
    throw error;
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
