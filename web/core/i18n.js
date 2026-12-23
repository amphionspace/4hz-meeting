'use strict';
// 界面语言（简体中文 / English）。中文写在代码里，是原文也是查找键；英文译文放在 web/i18n/en-*.js，按界面分文件。
// 语言：URL 参数 lang（壳可指定）> 本机保存的选择 > 默认中文。选择保存在 localStorage「fourhz-lang」：zh / en / system（跟随浏览器）。
// 用法：t('共 {n} 人', {n: 3})；静态页面在加载时由 translatePage() 按原文整体替换文本和 placeholder / title / aria-label。
(() => {
  const KEY = 'fourhz-lang';
  let asked = '', saved = '';
  try { asked = new URLSearchParams(location.search).get('lang') || ''; } catch (e) {}
  try { saved = localStorage.getItem(KEY) || ''; } catch (e) {}
  const browserEn = !/^zh\b/i.test(navigator.language || 'zh');
  const pick = value => value === 'en' ? 'en' : value === 'zh' ? 'zh' : value === 'system' ? (browserEn ? 'en' : 'zh') : '';
  const lang = pick(asked.toLowerCase().slice(0, 2) === 'en' ? 'en' : asked ? 'zh' : '') || pick(saved) || 'zh';
  document.documentElement.lang = lang === 'en' ? 'en' : 'zh-CN';
  const EN = new Map();

  /** 登记一批英文译文：{中文原文: 英文}。 */
  function add(table) { for (const [zh, en] of Object.entries(table)) EN.set(zh, en); }

  /** 取当前语言的文字；{name} 换成 vars 里的值。没有译文时用中文原文。 */
  function t(zh, vars) {
    let text = lang === 'en' ? (EN.get(zh) ?? zh) : zh;
    if (vars) text = text.replace(/\{(\w+)\}/g, (all, name) => (name in vars ? String(vars[name]) : all));
    return text;
  }

  const ATTRS = ['placeholder', 'title', 'aria-label', 'alt'];
  /** 把 root 下的静态文字换成英文：文本节点和常用属性按去掉首尾空白后的原文整体查表。 */
  function translatePage(root = document.body) {
    if (lang !== 'en' || !root) return;
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const raw = node.nodeValue, text = raw.trim();
      if (text && EN.has(text)) node.nodeValue = raw.replace(text, EN.get(text));
    }
    for (const el of root.querySelectorAll('[placeholder],[title],[aria-label],[alt]'))
      for (const name of ATTRS) { const value = el.getAttribute(name); if (value && EN.has(value.trim())) el.setAttribute(name, EN.get(value.trim())); }
    if (EN.has(document.title)) document.title = EN.get(document.title);
  }

  /** 保存选择并重新加载页面（录音中由调用方先拦下）。 */
  function choose(value) {
    try { localStorage.setItem(KEY, value); } catch (e) {}
    location.reload();
  }
  let choice = 'zh';
  try { choice = ['zh', 'en', 'system'].includes(saved) ? saved : 'zh'; } catch (e) {}

  window.I18N = {lang, add, t, translatePage, choose, choice, en: lang === 'en'};
  window.t = t;
  // 各脚本在 DOMContentLoaded 之后才会读页面文字，所以译文文件（在本文件之后、业务脚本之前加载）登记完就在这里统一替换。
  document.addEventListener('DOMContentLoaded', () => translatePage(), {once: true});
})();
