'use strict';
(() => {
  const el=id=>document.getElementById(id);
  // 说话人人数上限：存本机，下次录音生效（键名沿用旧版，升级后原来的选择不变）。
  try{const limit=Number(localStorage.getItem('fourhz-auto-limit'));if(localStorage.getItem('fourhz-auto-limit')!==null&&Number.isInteger(limit)&&limit>=0&&limit<=8)el('speakerLimit').value=String(limit);}catch(e){}
  el('speakerLimit').onchange=()=>{try{localStorage.setItem('fourhz-auto-limit',el('speakerLimit').value);}catch(e){}};
  el('openServiceKeys').onclick=()=>settingsCategory('conversation');
  // 界面语言：换了就重新加载页面；录音中不换（重新加载会中断录音）。
  el('uiLanguage').value=window.I18N?.choice||'zh';
  el('uiLanguage').onchange=()=>{if(window.isRecordingActive?.()){el('uiLanguage').value=window.I18N.choice;el('uiLanguageStatus').textContent=t('录音进行中，结束后再切换语言。');return;}window.I18N.choose(el('uiLanguage').value);};
  // 「服务与密钥」里每项的配置状态。
  async function refreshServiceStates(){
    const set=(id,ok,text)=>{el(id).textContent=text||(ok?t('已配置'):t('未配置'));el(id).classList.toggle('ok',!!ok);};
    await refreshMeetingStatus();
    set('stateLlm',!!(el('conversationEndpoint').value.trim()&&el('conversationModel').value.trim()),el('conversationEndpoint').value.trim()&&el('conversationModel').value.trim()?t('已配置'):t('未配置（可选）'));
  }
  const meetingForm = el('meetingKeyForm');
  const meetingKey = el('meetingKey');
  const meetingStatus = el('meetingKeyStatus');
  const region = el('meetingRegion'), urlRow = el('meetingUrlRow'), url = el('meetingUrl'), regionStatus = el('meetingRegionStatus');
  let service = null;  // 本机服务返回的地区状态：{configured, region, custom_url, locked, keys}
  const regionNames = {cn: t('中国大陆'), global: t('海外'), custom: t('自建服务')};
  const post = body => fetch('/api/speaker-stream', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(body)});
  // 选中的地区相对当前在用的：在用 / 已保存未使用 / 未设置。
  function showRegion() {
    const chosen = region.value;
    urlRow.hidden = chosen !== 'custom';
    if (!service) return;
    const saved = chosen === 'custom' ? service.keys.custom && url.value.trim() === service.custom_url : service.keys[chosen];
    regionStatus.textContent = service.locked ? t('启动时指定了服务地址，这里不能切换：{url}', {url: service.custom_url})
      : chosen === service.region && service.configured ? t('正在使用{region}的服务。', {region: regionNames[chosen]})
      : saved ? t('{region}的 Key 已保存：点「使用这个地区」切过去，或输入新 Key 覆盖。', {region: regionNames[chosen]})
      : t('还没有{region}的 Key：输入后保存即切换到这个地区。', {region: regionNames[chosen]});
    useRegion.hidden = service.locked || !saved || (chosen === service.region && service.configured);
    region.disabled = service.locked;
  }
  async function refreshMeetingStatus() {
    const state = el('stateMeeting');
    try {
      const response = await post({action: 'status'});
      if (!response.ok) throw new Error();
      service = await response.json();
      const configured = service.configured;
      state.textContent = configured ? t('已配置 · {region}', {region: regionNames[service.region] || ''}) : t('待配置');
      state.classList.toggle('ok', Boolean(configured));
      meetingKey.placeholder = configured ? t('输入新密钥可更新') : t('输入会议密钥');
      if (document.activeElement !== region) region.value = service.region || 'cn';
      if (document.activeElement !== url) url.value = service.custom_url || '';
      showRegion();
    } catch {
      state.textContent = t('状态暂不可用');
      state.classList.remove('ok');
    }
  }
  const useRegion = document.createElement('button');
  useRegion.type = 'button'; useRegion.className = 'secondary'; useRegion.textContent = t('使用这个地区'); useRegion.hidden = true;
  region.onchange = showRegion;
  url.oninput = showRegion;
  async function switchRegion(body) {
    if (window.isRecordingActive?.()) { meetingStatus.textContent = t('会议进行中，结束后再切换服务地区。'); return false; }
    const response = await post(body);
    if (response.status === 409) { meetingStatus.textContent = t('会议进行中，结束后再切换服务地区。'); return false; }
    if (!response.ok) throw new Error();
    return true;
  }
  useRegion.onclick = async () => {
    useRegion.disabled = true;
    try {
      if (await switchRegion({action: 'region', region: region.value, url: url.value.trim()})) meetingStatus.textContent = t('已切换到{region}。', {region: regionNames[region.value]});
    } catch { meetingStatus.textContent = region.value === 'custom' ? t('服务地址不对：要以 wss:// 开头。') : t('切换失败，请重试。'); }
    finally { useRegion.disabled = false; await refreshMeetingStatus(); }
  };
  el('meetingSetup').onclick = () => {
    showPage('settingsPage');
    settingsCategory('conversation');
    refreshMeetingStatus();
    meetingKey.focus();
  };
  meetingForm.onsubmit = async event => {
    event.preventDefault();
    const key = meetingKey.value.trim();
    if (!key) {
      meetingStatus.textContent = t('请输入会议密钥。');
      return;
    }
    if (region.value === 'custom' && !/^wss:\/\/[^/@#\s]+/.test(url.value.trim())) {
      meetingStatus.textContent = t('自建服务要填服务地址，以 wss:// 开头。');
      url.focus();
      return;
    }
    const button = meetingForm.querySelector('button');
    button.disabled = true;
    try {
      const changing = !service || region.value !== service.region || (region.value === 'custom' && url.value.trim() !== service.custom_url);
      if (changing && window.isRecordingActive?.()) { meetingStatus.textContent = t('会议进行中，结束后再切换服务地区。'); return; }
      const result = await saveCredentialUpdate('/api/speaker-stream', { action: 'key', key, ...(service?.locked ? {} : {region: region.value, url: url.value.trim()}) });
      if (meetingKey.value.trim() === key) meetingKey.value = '';
      meetingStatus.textContent = result.deferred ? t('已暂存，当前录音结束后保存。') : t('已保存到本机。');
      if (!result.deferred) await refreshMeetingStatus();
    } catch {
      meetingStatus.textContent = t('保存失败，请重试。');
    } finally {
      button.disabled = false;
    }
  };
  meetingForm.querySelector('button').after(useRegion);
  for(const id of ['conversationCategory','openServiceKeys','settingsNav','settingsToggle'])el(id).addEventListener('click',refreshServiceStates);
  el('conversationSave').addEventListener('click',()=>setTimeout(refreshServiceStates,800));
  let pageMs=null;
  function startupSamples(){try{const value=JSON.parse(localStorage.getItem('fourhz-startup-samples')||'[]');return Array.isArray(value)?value.filter(item=>item&&Number.isFinite(item.at)).slice(-20):[];}catch(e){return [];}}
  window.addEventListener('load',()=>setTimeout(()=>{const nav=performance.getEntriesByType('navigation')[0];pageMs=nav&&nav.domContentLoadedEventEnd>0?Math.round(nav.domContentLoadedEventEnd-nav.startTime):null;try{const samples=startupSamples();samples.push({at:Date.now(),pageMs});localStorage.setItem('fourhz-startup-samples',JSON.stringify(samples.slice(-20)));}catch(e){}},0));
  function audioStoreCheck(){return new Promise(resolve=>{let timer;try{if(!database){resolve(false);return;}const tx=database.transaction('recordings','readonly'),req=tx.objectStore('recordings').count();timer=setTimeout(()=>resolve(false),3000);req.onsuccess=()=>{clearTimeout(timer);resolve(true);};req.onerror=()=>{clearTimeout(timer);resolve(false);};}catch(e){clearTimeout(timer);resolve(false);}});}
  el('healthRefresh').onclick=async()=>{const stats=el('healthStats'),checks=el('healthChecks');stats.replaceChildren();checks.textContent=t('正在检查本机状态…');let service=null,latency=null;try{const before=performance.now(),response=await fetch('/api/health',{cache:'no-store'});latency=Math.round(performance.now()-before);if(!response.ok)throw new Error();service=await response.json();}catch(e){}const store=await audioStoreCheck();const rows=[[t('服务初始化'),service&&Number.isFinite(service.server_ready_ms)?t('{n} 秒',{n:(service.server_ready_ms/1000).toFixed(2)}):t('不可用')],[t('页面打开 → 页面就绪'),pageMs===null?t('不可用'):t('{n} 秒',{n:(pageMs/1000).toFixed(2)})],[t('本机服务往返'),latency===null?t('不可用'):t('{n} 毫秒',{n:latency})]];for(const [label,value] of rows){const div=document.createElement('div'),strong=document.createElement('strong');div.append(document.createTextNode(label));strong.textContent=value;div.append(strong);stats.append(div);}checks.textContent=t('本地服务 · {a}　　音频库读取 · {b}',{a:service?t('通过'):t('不可用'),b:store?t('通过'):t('不可用')});el('healthHistory').textContent=t('已保留 {n} 次页面启动记录。服务初始化时间从 Python 脚本启动后开始计算。',{n:startupSamples().length});const resources=el('healthResources');resources.replaceChildren();const entries=performance.getEntriesByType('resource').filter(entry=>{try{return new URL(entry.name).origin===location.origin;}catch(e){return false;}}).sort((a,b)=>b.duration-a.duration).slice(0,5);if(!entries.length){resources.textContent=t('没有可用的资源耗时。');return;}for(const entry of entries){const row=document.createElement('p');row.textContent=`${new URL(entry.name).pathname} · `+t('{n} 毫秒',{n:Math.round(entry.duration)});resources.append(row);}};
})();
