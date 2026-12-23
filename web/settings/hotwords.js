'use strict';
// 「我的 → 语音识别 → 手填热词」：开会时整份发给会议服务，对所有说话人生效；只存本机，最多 30 个（服务端上限）。
// 存储键沿用旧版的 people-global-hotwords，升级后原来填的词不丢。
(() => {
  const KEY = 'people-global-hotwords', LIMIT = 30;
  const el = id => document.getElementById(id);
  const words = text => [...new Set(String(text || '').split(/[,，、;；\n]/).map(w => w.trim().slice(0, 30)).filter(Boolean))];
  function saved() {
    try { const v = JSON.parse(localStorage.getItem(KEY) || '[]'); return Array.isArray(v) ? words(v.join('\n')) : []; } catch (e) { return []; }
  }
  // meeting-transcriber.js 开会前取这一份。
  window.meetingHotwords = () => saved().slice(0, LIMIT);
  const input = el('recognitionHotwords'), status = el('recognitionHotwordsStatus');
  input.value = saved().join('，');
  el('recognitionHotwordsForm').onsubmit = event => {
    event.preventDefault();
    const list = words(input.value);
    if (list.length > LIMIT) { status.textContent = t('热词最多 {n} 个。', {n: LIMIT}); return; }
    try { localStorage.setItem(KEY, JSON.stringify(list)); } catch (e) { status.textContent = t('热词保存失败。'); return; }
    input.value = list.join('，');
    status.textContent = t('已保存，下次识别生效。');
  };
})();
