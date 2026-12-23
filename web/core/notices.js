'use strict';
(() => {
  const dialog=document.getElementById('noticeDialog'),message=document.getElementById('noticeText'),close=document.getElementById('noticeClose');
  const queue=[],seen=new Map();let lastFocus=null;
  function next(){if(dialog.open||!queue.length)return;const text=queue.shift();message.textContent=text;lastFocus=document.activeElement;dialog.showModal();close.focus();}
  window.showNotice=(text,options={})=>{text=String(text||'').trim();if(!text)return;const now=Date.now(),last=seen.get(text)||0;if(!options.force && now-last<60000)return;seen.set(text,now);if(dialog.open&&message.textContent===text||queue.includes(text))return;queue.push(text);next();};
  close.onclick=()=>dialog.close();dialog.addEventListener('close',()=>{if(lastFocus?.isConnected)lastFocus.focus({preventScroll:true});next();});
  const actionable=/(请先|请在|请输入|请选择|请检查|请使用|请允许|失败|无法|不可用|发生错误|未完成|未确认|已中断|连接中断|连接失败|积压|超时|不足|不能超过|最多选择|暂不支持|已停止)/;
  // 英文界面的同类说法（只在英文界面用，中文界面的判断不变）。
  const actionableEn=/\b(?:please|fail(?:ed|s|ure)?|unable|unavailable|error|incomplete|unconfirmed|interrupted|connection (?:lost|dropped)|timed out|insufficient|not enough|cannot exceed|can['’]t exceed|at most|up to \d+|not supported|stopped|backlog)\b|(?:^|[.;:!?]\s+)(?:first|check|enter|select|choose|allow)\b/i;
  const isActionable=text=>actionable.test(text)||(window.I18N?.en===true&&actionableEn.test(text));
  const ids=['message','meetingKeyStatus','conversationConfigStatus','displayStatus'];
  for (const id of ids) {
    const el = document.getElementById(id);
    if (!el) continue;
    let previous = el.textContent;
    new MutationObserver(() => {
      const text = el.textContent.trim();
      const liveStatus = id === 'message';
      if (text && text !== previous && isActionable(text) &&
          !(liveStatus && window.isRecordingActive?.())) window.showNotice(text);
      previous = text;
    }).observe(el, {childList: true, characterData: true, subtree: true});
  }
  const relevant=new Set(['defaultTranscribe','speakerLimit']);
  function report(control){if(!control||!relevant.has(control.id)||!window.isRecordingActive?.())return;window.showNotice(t('设置已更新，本次录音继续使用原设置；新设置将在下次录音生效。'),{force:true});}
  document.getElementById('settingsPage').addEventListener('change',event=>{if(event.isTrusted)queueMicrotask(()=>report(event.target));});
  document.addEventListener('settings-user-choice',event=>queueMicrotask(()=>report(event.detail)));
})();
