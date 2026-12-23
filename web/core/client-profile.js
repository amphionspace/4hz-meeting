'use strict';
// 客户端配置：同一份页面在桌面、手机用不同的布局。
// 壳显式指定优先（?client=mobile|desktop 或壳注入 window.fourhzClient），否则按设备判断：手机、平板为 mobile，其余为 desktop。
// 结果写在 <html data-client="…">，样式据此决定布局。
(() => {
  let asked = '';
  try { asked = new URLSearchParams(location.search).get('client') || ''; } catch (e) {}
  asked = asked || window.fourhzClient || '';
  const ua = navigator.userAgent || '';
  const touchPhone = /OpenHarmony|HarmonyOS|ArkWeb|Android|iPhone|iPad|Mobile/i.test(ua)
    || (window.matchMedia?.('(pointer: coarse)').matches && Math.min(screen.width, screen.height) < 700);
  const client = ['desktop', 'mobile'].includes(asked) ? asked : (touchPhone ? 'mobile' : 'desktop');
  document.documentElement.dataset.client = client;
  // 录音背贴（设备管理）：可选功能，默认关闭；壳或测试可注入 window.fourhzDevices = true 打开。
  const devices = typeof window.fourhzDevices === 'boolean' ? window.fourhzDevices : false;
  window.fourhzProfile = {client, devices};
})();
