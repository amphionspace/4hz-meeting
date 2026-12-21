const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const url = process.env.APP_URL || 'http://127.0.0.1:18765';

async function verify(browser, width, mobile) {
  const page = await browser.newPage({
    viewport: { width, height: 800 }, isMobile: mobile, hasTouch: mobile,
    permissions: ['microphone'],
  });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  try {
    await page.goto(url);
    await page.locator('#settingsNav').click();
    const categoriesFit = await page.locator('.settings-categories').evaluate(group => {
      const { left, right } = group.getBoundingClientRect();
      // 只看显示出来的分类（手机不提供插件页，「插件」按钮不渲染）。
      return [...group.querySelectorAll('button')].filter(button => button.getClientRects().length).every(button => {
        const rect = button.getBoundingClientRect();
        return rect.left >= left && rect.right <= right && rect.height >= 44;
      });
    });
    assert.ok(categoriesFit);
    await page.locator('#settingsBack').click();
    await page.locator('#historyNav').click();
    await page.locator('#homeNav').click();
    await page.evaluate(() => {
      MeetingTranscriber = class {
        constructor(onText, onStatus) {
          this.onText = onText;
          this.onStatus = onStatus;
        }
        async start() {
          const text = '移动录音布局验证。';
          this.timer = setTimeout(() => {
            this.onText(text, this.segments());
            this.onStatus('转写连接中断，原音仍在录制。');
          }, 100);
        }
        text() { return '移动录音布局验证。'; }
        segments() { return [{ id: 1, speaker: 'S1', text: this.text(), final: true }]; }
        async stop() { clearTimeout(this.timer); return true; }
      };
    });
    await page.getByLabel('录音名称').fill('界面验证录音');
    await page.locator('#start').click();
    await page.locator('#liveText').getByText('移动录音布局验证。').waitFor();
    await page.locator('#message').getByText(/转写连接中断/).waitFor();
    assert.ok(!await page.locator('#noticeDialog').isVisible());

    const layout = await page.evaluate(() => {
      const stop = document.querySelector('#stop').getBoundingClientRect();
      const nav = document.querySelector('.sidebar nav').getBoundingClientRect();
      const wave = document.querySelector('#wave').getBoundingClientRect();
      const field = document.querySelector('#recordName').getBoundingClientRect();
      return {
        fits: document.documentElement.scrollWidth === innerWidth,
        stopHeight: stop.height,
        stopAboveNav: stop.bottom <= nav.top,
        waveClear: wave.left >= field.right && (wave.right <= stop.left || wave.bottom <= stop.top),
      };
    });
    assert.ok(layout.fits && layout.stopHeight >= 44 && layout.waveClear, JSON.stringify(layout));
    if (mobile) {
      assert.ok(layout.stopAboveNav, JSON.stringify(layout));
      const longWarning = '当前网络传输较慢，录音仍在进行，结束后可以回听完整原音。'.repeat(3);
      await page.evaluate(() => {
        showMessage('');
        updateLiveText('', Array.from({ length: 24 }, (_, id) => ({
          id, speaker: 'S1', text: '长句换行后仍能查看当前发言。'.repeat(4), final: true,
        })));
      });
      const waitForLatest = () => page.waitForFunction(() => {
        const panel = $('liveText');
        return $('followLatest').hidden && Math.abs(panel.scrollHeight - panel.clientHeight - panel.scrollTop) <= 1;
      }, null, { timeout: 3000 });
      await waitForLatest();
      const viewports = [
        { width: 362, height: 740 }, { width: 320, height: 568 },
        { width: 600, height: 340 }, { width: 760, height: 340 },
      ];
      for (const viewport of viewports) {
        await page.setViewportSize(viewport);
        const panel = page.locator('#liveText');
        await waitForLatest();
        await page.evaluate(warning => showMessage(warning), longWarning);
        await waitForLatest();
        await panel.evaluate(el => { el.scrollTop = 0; });
        const follow = page.locator('#followLatest');
        await follow.waitFor();
        await page.evaluate(warning => showMessage(warning + warning), longWarning);
        const scrollTop = await panel.evaluate(el => new Promise(resolve => requestAnimationFrame(() => {
          resolve(el.scrollTop);
        })));
        assert.equal(scrollTop, 0);
        await page.evaluate(warning => showMessage(warning), longWarning);
        const reading = await panel.evaluate(el => ({
          bottom: el.getBoundingClientRect().bottom,
          followTop: $('followLatest').getBoundingClientRect().top,
          controlsTop: $('stop').closest('.live-actions').getBoundingClientRect().top,
        }));
        assert.ok(reading.bottom <= reading.followTop && reading.bottom <= reading.controlsTop, JSON.stringify(reading));
        await follow.click();
        await follow.waitFor({ state: 'hidden' });
        await waitForLatest();
        const last = await panel.evaluate(el => ({
          textBottom: el.lastElementChild.getBoundingClientRect().bottom,
          panelBottom: el.getBoundingClientRect().bottom,
          paneBottom: el.closest('.record-content').getBoundingClientRect().bottom,
          controlsTop: $('stop').closest('.live-actions').getBoundingClientRect().top,
          controlsBottom: $('stop').closest('.live-actions').getBoundingClientRect().bottom,
          navTop: document.querySelector('.sidebar nav').getBoundingClientRect().top,
        }));
        assert.ok(last.controlsBottom <= last.navTop + 1, JSON.stringify(last));
        assert.ok(last.textBottom <= Math.min(last.panelBottom, last.paneBottom, last.controlsTop) + 1, JSON.stringify(last));
        await page.evaluate(() => showMessage(''));
        await waitForLatest();
      }
      await page.setViewportSize({ width, height: 800 });
    }

    await page.locator('#discard').click();
    await page.locator('#confirmDialog').getByRole('button', { name: '取消' }).waitFor();
    await page.keyboard.press('Escape');
    await page.locator('#confirmDialog').waitFor({ state: 'hidden' });
    await page.locator('#stop').click();
    await page.locator('#start').waitFor();
    await page.reload();
    // 历史页现在是「记忆」列表：按录音标题打开。
    await page.locator('#historyNav').click();
    await page.locator('#all .item').filter({ hasText: '界面验证录音' }).first().locator('.open').click();
    await page.locator('#detailTranscript').getByText('移动录音布局验证。').waitFor();
    await page.waitForFunction(() => document.querySelector('#player').readyState >= 1);
    assert.equal(await page.locator('#historyNav').getAttribute('aria-current'), 'page');
    await page.locator('#delete').click();
    await page.locator('#confirmDialog').getByRole('button', { name: '取消' }).click();
    await page.locator('#detailTitle').getByText('界面验证录音').waitFor();
    assert.deepEqual(errors, []);
    if (process.env.FOURHZ_UI_SCREENSHOTS) {
      await page.screenshot({ path: process.env.FOURHZ_UI_SCREENSHOTS + '/detail-' + width + '.png' });
    }
  } finally {
    await page.close();
  }
}

(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROME_PATH,
    args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'],
  });
  try {
    await verify(browser, 362, true);
    await verify(browser, 1440, false);
    console.log('Responsive settings, recording, inline failure, save and playback: passed');
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
