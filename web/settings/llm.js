'use strict';
// 「设置 → 服务与密钥 → 大模型」：OpenAI 兼容接口的地址、模型和密钥，可选。
// 填了才用于会议中识别姓名和热词（meeting-transcriber.js、name-finder.js）和 AI 实时总结（live-summary.js）；
// 不填时录音、按人转写都照常工作。地址和模型名存本机 localStorage，密钥交给本机后端保存（/api/conversation-key）。
(() => {
  const endpoint = $('conversationEndpoint'), model = $('conversationModel'), key = $('conversationKey');
  try { endpoint.value = localStorage.getItem('conversation-endpoint') || endpoint.value; model.value = localStorage.getItem('conversation-model') || ''; } catch (_) {}
  const initialEndpoint = endpoint.value, initialModel = model.value;
  fetch('/api/conversation-default').then(r => r.json()).then(data => {
    if (data.configured && (data.saved || !initialModel) && endpoint.value === initialEndpoint && model.value === initialModel && !key.value) {
      endpoint.value = data.endpoint;
      model.value = data.model;
      $('conversationConfigStatus').textContent = t('已读取本机模型设置。');
    }
  }).catch(() => {});
  $('conversationSave').onclick = async () => {
    try {
      const url = endpoint.value.trim(), name = model.value.trim();
      if (!url || !name) throw new Error(t('请填写服务地址和模型名称。'));
      const credential = key.value.trim();
      const r = await fetch('/api/conversation-key', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({endpoint: url, model: name, ...(credential ? {key: credential} : {})})});
      if (!r.ok) throw new Error(t('设置保存失败，请检查服务地址、模型名称和密钥。'));
      if (key.value.trim() === credential) key.value = '';
      try { localStorage.setItem('conversation-endpoint', url); localStorage.setItem('conversation-model', name); } catch (_) {}
      $('conversationConfigStatus').textContent = t('设置已保存。使用远程地址时，相关转写会发送到所填服务。');
    } catch (e) { $('conversationConfigStatus').textContent = e.message || t('设置保存失败。'); }
  };
})();
