'use strict';
const $ = id => document.getElementById(id);
// 版本号：桌面侧栏底部显示一次；「我的 → 关于」里也显示（手机上侧栏不显示版本）。
fetch('/version.json').then(async response => {
  if (!response.ok) throw new Error('version ' + response.status);
  const {version} = await response.json();
  $('aboutVersion').textContent = '版本 ' + version;
  if (window.fourhzProfile?.client === 'mobile') return;
  const label = $('appVersion');
  label.textContent = 'V' + version;
  label.setAttribute('aria-label', '版本 ' + version);
  label.hidden = false;
}).catch(error => { $('aboutVersion').textContent = '版本号暂时读不到'; console.warn('无法读取版本', error); });
let database, recorder, stream, started, clock, chunks = [], draft=null, draftTimer=null, selected, playerUrl, transcriber, saving=false, wave, discardCurrent=false, displayFlow=null;
const pendingFinishes=new Set(), unsavedBackups=new Set();
let historySpeaker='all', liveSpeakerNames=Object.create(null), liveSpeakerAssignments=Object.create(null), editingSpeakerKey='', activeDiarization=false;
window.isRecordingActive=()=>!!recorder && recorder.state!=='inactive';
const deferredCredentials=new Map();let deferredCredentialTimer=null,deferredCredentialFlushing=false;
function scheduleDeferredCredentials(){if(deferredCredentialTimer||!deferredCredentials.size)return;deferredCredentialTimer=setTimeout(async()=>{deferredCredentialTimer=null;if(window.isRecordingActive()||saving||pendingFinishes.size){scheduleDeferredCredentials();return;}if(deferredCredentialFlushing)return;deferredCredentialFlushing=true;let failed=false;for(const [id,entry] of [...deferredCredentials]){try{const response=await fetch(entry.url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(entry.payload)});if(!response.ok)throw new Error();}catch(e){failed=true;}if(deferredCredentials.get(id)===entry)deferredCredentials.delete(id);}deferredCredentialFlushing=false;if(failed)window.showNotice?.('暂存的密钥保存失败，请在设置中重新输入并保存。');else window.showNotice?.('录音处理完成，暂存的密钥已保存，将用于下次录音。');scheduleDeferredCredentials();},300);}
window.saveCredentialUpdate=async(url,payload)=>{if(window.isRecordingActive()||saving||pendingFinishes.size){const id=url+':'+(payload.service||payload.endpoint||'');deferredCredentials.set(id,{url,payload});scheduleDeferredCredentials();return {deferred:true};}const response=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});if(!response.ok)throw new Error('保存失败');return {deferred:false};};

const speakerKey=label=>'speaker:'+label;
function speakerDisplay(key,fallback,names=liveSpeakerNames){
  if(Object.hasOwn(names,key)&&names[key])return names[key];
  // 自动认出的名字和别人手动改的名字重名：手动的优先，这位显示他的默认名（一场里不出现同名的人）。
  if(names===liveSpeakerNames&&key.startsWith('speaker:')&&fallback&&Object.entries(names).some(([other,name])=>other!==key&&name===fallback))return formatSpeakerLabel(key.slice(8));
  return fallback;
}
// 点发言标签：改本场显示的名字；这位是按声音认出的已知的人时，还可以更正「不是他」（docs/live-recognition.md）。
async function editLiveSpeaker(key,fallback){if(!recorder || recorder.state!=='recording')return;editingSpeakerKey=key;$('speakerRenameTitle').textContent='修改说话人名称';
  const label=key.startsWith('speaker:')?key.slice(8):'',known=label&&transcriber?.recognized?.(label);
  $('speakerNotKnown').hidden=!known;$('speakerNotKnown').textContent=known?`不是${known.name}`:'';
  $('speakerNotKnown').onclick=known?()=>{transcriber?.notHim?.(label);closeSpeakerRename();}:null;
  $('speakerRenameHint').textContent=known?`按声音认出是「${known.name}」。认错了点「不是${known.name}」，会后另存为新人物；也可以只改本场显示的名字。`:fallback+' · 名称仅用于本次录音。';$('speakerRenameInput').value=liveSpeakerNames[key]||'';let select=$('speakerKnownPerson');if(!select){select=document.createElement('select');select.id='speakerKnownPerson';select.setAttribute('aria-label','归属到已知人物');const label=document.createElement('label');label.textContent='归属到已知人物';label.htmlFor=select.id;$('speakerRenameInput').after(label,select);}select.replaceChildren(new Option('不指定',''));try{for(const person of await window.peopleMemory?.all?.()||[])select.append(new Option(person.name||'未命名说话人',person.id));}catch(e){}select.value=liveSpeakerAssignments[key]||'';$('speakerRenameDialog').hidden=false;$('speakerRenameInput').focus();}
function closeSpeakerRename(){editingSpeakerKey='';$('speakerRenameDialog').hidden=true;}
$('speakerRenameCancel').onclick=closeSpeakerRename;
$('speakerRenameDialog').addEventListener('keydown',event=>{if(event.key==='Escape')closeSpeakerRename();});
// 重新算一遍名字（卡片上「撤销」自动改名后用）。
window.refreshSpeakerNames=()=>{if(displayFlow)displayFlow.emit();};
// 「听到名字自动改名」：默认开。关掉后听到的名字只作为卡片上的建议（点「采用」才换）。
let autoHeardName=true;try{autoHeardName=localStorage.getItem('fourhz-auto-heard-name')!=='false';}catch(e){}
window.autoApplyHeardName=()=>autoHeardName;
// 说话人卡片上「采用」会上听到的名字：等同手动改名。
window.applySpeakerName=(id,name)=>{const key=speakerKey(id);if(!name||Object.values(liveSpeakerNames).includes(name))return;liveSpeakerNames[key]=name;if(displayFlow)displayFlow.emit();};
$('speakerRenameForm').onsubmit=event=>{event.preventDefault();if(!editingSpeakerKey || recorder?.state!=='recording'){closeSpeakerRename();return;}const name=$('speakerRenameInput').value.trim();if(/[\x00-\x1f\x7f]/.test(name)){showMessage('说话人名称请使用单行文字。','error');return;}
  // 一场里不许两个人同名：已经有人叫这个名字，就不改，提示用「合并」或换个名字。
  if(name&&(window.recordingView?.discovered()||[]).some(speaker=>speakerKey(speaker.id)!==editingSpeakerKey&&speaker.name===name)){$('speakerRenameHint').textContent=`已经有人叫「${name}」：是同一个人请在说话人面板里用「合并」，不是就换个名字。`;$('speakerRenameInput').focus();return;}const person=$('speakerKnownPerson')?.value;if(name)liveSpeakerNames[editingSpeakerKey]=name;else delete liveSpeakerNames[editingSpeakerKey];if(person)liveSpeakerAssignments[editingSpeakerKey]=person;else delete liveSpeakerAssignments[editingSpeakerKey];closeSpeakerRename();if(displayFlow)displayFlow.emit();};
const request = req => new Promise((resolve, reject) => { req.onsuccess = () => resolve(req.result); req.onerror = () => reject(req.error); });
const done = tx => new Promise((resolve, reject) => { tx.oncomplete = resolve; tx.onabort = tx.onerror = () => reject(tx.error || new Error('保存失败')); });
async function init() {
  // 第 2 版加了录音草稿表（recording-draft.js）：录音边录边存，App 被杀后下次打开自动恢复。
  const req = indexedDB.open('fourhz-audio', 2);
  req.onupgradeneeded = () => recordingDraft.upgrade(req.result);
  database = await request(req); await render();
  recordingDraft.persist();
  await recoverDrafts();
}
async function recoverDrafts(){
  let items=[];
  try{items=await recordingDraft.recover(database,draft?.id||null);}catch(e){showMessage('上次中断的录音恢复失败，数据仍保留在本机，下次打开会再试。','error');return;}
  if(!items.length)return;
  const minutes=Math.max(1,Math.round(items.reduce((n,r)=>n+(r.duration||0),0)/60000));
  try{await render();}catch(e){}
  showMessage(`上次录音意外中断，已恢复约 ${minutes} 分钟，可在「会议」里查看。`,'warn');
  window.scheduleMemoryRefresh?.();
}
// 录音中每 10 秒把新录的音频和当前转写写进草稿；切到后台时立即写一次。
const DRAFT_INTERVAL=Number(window.fourhzDraftInterval)||10000;
function draftSnapshot(){
  const t=transcriber;let segments=[],turns=[],text='';
  try{segments=t?.segments?.()||[];turns=t?.laneTurns?.()||[];text=t?.text?.()||'';}catch(e){}
  return {name:$('recordName').value.trim()||`录音 ${date(started)}`,duration:recordingElapsed(),speakerNames:{...liveSpeakerNames},transcript:text,segments,turns};
}
function flushDraft(){if(draft&&recorder?.state==='recording'){try{recorder.requestData();}catch(e){}setTimeout(()=>draft?.flush(draftSnapshot()),50);}}
document.addEventListener('visibilitychange',()=>{if(document.visibilityState==='hidden')flushDraft();});
window.addEventListener('pagehide',flushDraft);
// 开始前看一眼剩余空间：按每小时约 60 MB 估算，不到 2 小时就提醒，不拦着录。
async function warnStorage(){
  const bytes=await recordingDraft.free();if(bytes==null)return;
  const hours=bytes/(60*1024*1024);
  if(hours<2)showMessage(`本机剩余空间约 ${Math.floor(bytes/1048576)} MB，大约还能录 ${hours<1?'不到 1':Math.floor(hours)} 小时。`,'warn');
}
async function records() { return (await request(database.transaction('recordings').objectStore('recordings').getAll())).sort((a,b) => b.created - a.created); }
// 多音轨视图：录音时跟着时间走，详情页跟着播放走、点轨道跳转。
let liveLaneSegments=[];
let recordingPausedAt=0, recordingPausedTime=0;
function recordingElapsed(now=Date.now()){
  return (recordingPausedAt || now)-started-recordingPausedTime;
}
// 录音时只留一行「N 人发言 · 正在说：某人」，轨迹按需展开：说话人多时整块轨迹会把实时文字挤到很小。
let lanesOpen=true;
function renderLiveLanes(){
  if(!window.speakerLanes)return;
  const names=new Map(liveLaneSegments.filter(s=>s.speaker).map(s=>[s.speaker,speakerDisplay(speakerKey(s.speaker),s.speakerName||formatSpeakerLabel(s.speaker))]));
  const turns=window.isRecordingActive()&&transcriber?.laneTurns?transcriber.laneTurns():[];
  const nameOf=t=>names.get(t.speaker)||formatSpeakerLabel(t.speaker);
  const list=speakerLanes.lanes(turns,nameOf),t=window.isRecordingActive()&&started?recordingElapsed()/1000:null;
  for(const lane of list) lane.color=window.recordingView.color(lane.speaker);
  const latest=turns.reduce((a,b)=>!a||b.end>=a.end?b:a,null);
  $('lanesToggle').hidden=list.length===0;
  $('lanesSummary').textContent=list.length===0?'':`${list.length} 人发言${latest?` · 最近：${nameOf(latest)}`:''}`;
  $('lanesToggle').setAttribute('aria-expanded',String(lanesOpen&&list.length>0));
  const options={span:Math.max(1,t||0,...list.flatMap(l=>l.bars.map(b=>b[1]))),startTime:started,head:t};
  if(lanesOpen||list.length===0)speakerLanes.render($('liveLanes'),list,options);
  if(list.length>0&&!lanesOpen)$('liveLanes').hidden=true;
}
$('lanesToggle').onclick=()=>{lanesOpen=!lanesOpen;renderLiveLanes();};
setInterval(()=>{
  if (liveLaneSegments.length && window.isRecordingActive() && !$('home').hidden && !document.hidden) renderLiveLanes();
}, 1000);
function renderDetailLanes(item){if(!window.speakerLanes)return;const player=$('player'),nameOf=part=>window.peopleMemory?window.peopleMemory.nameIn(item,part):speakerDisplay(speakerKey(part.speaker),part.speakerName||formatSpeakerLabel(part.speaker),item.speakerNames||{});speakerLanes.render($('detailLanes'),speakerLanes.lanes(item.turns,t=>nameOf((item.segments||[]).find(s=>s.speaker===t.speaker)||{speaker:t.speaker})),{span:(player.duration&&Number.isFinite(player.duration)?player.duration:(item.duration||0)/1000)||undefined,head:player.src?player.currentTime:null,onSeek:player.src?t=>{player.currentTime=t;}:null});}
['timeupdate','loadedmetadata','seeked'].forEach(type=>$('player').addEventListener(type,()=>{if(selected&&!$('detail').hidden)renderDetailLanes(selected);}));
function liveParagraphs(parts){
  const groups=[];
  for(const part of parts||[]){if(!part.text)continue;const previous=groups.at(-1),start=Number.isFinite(part.rangeStart)?part.rangeStart:part.approximate?null:part.at,end=Number.isFinite(part.rangeEnd)?part.rangeEnd:start;
    const join=previous&&part.speaker&&part.speaker===previous.speaker&&!!part.hideSpeaker===!!previous.hideSpeaker&&Number.isFinite(start)&&Number.isFinite(previous._end)&&start>=previous._start&&start-previous._end<=6&&start-previous._start<=40&&previous.text.length+part.text.length<=260;
    if(join){const separator=/[A-Za-z0-9][.!?,;:'"）)]?$/.test(previous.text)&&/^[A-Za-z0-9]/.test(part.text)?' ':'';previous.text+=separator+part.text;previous._end=end;previous.final=previous.final!==false&&part.final!==false;}
    else groups.push({...part,_start:start,_end:end});
  }return groups;
}
function currentCaptionSegments() { return transcriber?.captionSegments?.(true) ?? liveLaneSegments; }
// 把一组转写段落画进一个列表（正文或下方「未确认说话人」区），按段落 id 复用已有的行。
function paintRows(panel,parts,hasSpeakers){
  const oldRows=new Map([...panel.children].map(row=>[row.dataset.turn,row]));
  let position=panel.firstElementChild,previousSpeaker=null;
  for(const part of parts){
    if(!part.text)continue;
    const key=String(part.id); let row=oldRows.get(key);
    if(!row){row=document.createElement('div');row.className='speaker-row';row.dataset.turn=key;const time=document.createElement('time');time.className='speaker-time';const tag=document.createElement('button');tag.type='button';tag.className='speaker-tag speaker-edit';const body=document.createElement('span');body.className='speaker-body';row.append(time,tag,body);}
    oldRows.delete(key);
    const time=row.firstElementChild, tag=time.nextElementSibling, body=row.lastElementChild;
    const second=part._start;
    time.hidden=!started||!Number.isFinite(second);
    time.textContent=time.hidden?'':new Date(started+second*1000).toLocaleTimeString('zh-CN',{hour12:false});
    const showPending=hasSpeakers&&!part.speaker;tag.hidden=!part.speaker&&!showPending;tag.disabled=showPending;tag.classList.toggle('speaker-unknown',showPending);
    const fallback=part.speakerName||formatSpeakerLabel(part.speaker);
    // 原文按发言时间挂在某人名下（还没注册好）：写「某人 · 待确认」，和右侧名单、时间轴一致；挂不上的才是「未分人」。
    const pendingLabel=part.raw?(part.candidate?window.speakerName({speaker:part.candidate})+' · 待确认':'未分人'):part.candidate ? window.speakerName({speaker:part.candidate})+' · 待核对' : part.ambient?'现场语音':'待识别';
    const tagText=showPending?pendingLabel:speakerDisplay(speakerKey(part.speaker),fallback);if(tag.textContent!==tagText)tag.textContent=tagText;tag.title=showPending?'暂时无法确认说话人':'修改'+tagText+'的名称';tag.setAttribute('aria-label',showPending?tagText:'修改'+tagText+'的名称');tag.onclick=showPending?null:()=>editLiveSpeaker(speakerKey(part.speaker),fallback);
    tag.style.setProperty('--speaker-tint',part.raw?(part.candidate?window.recordingView.color(part.candidate):'#8a94a6'):window.recordingView.color(part.speaker));
    tag.classList.add('speaker-colored');
    const readable=String(part.text).replace(/\r\n?/g,'\n').replace(/\n[\t ]*\n+/g,'\n').trim();if(body.textContent!==readable)body.textContent=readable;body.title=time?.hidden?'':`录音 ${time.textContent}`;
    row.dataset.final=part.final?'true':'false';row.dataset.raw=part.raw?'true':'false';
    row.dataset.continuation=String(!!part.speaker&&!showPending&&part.speaker===previousSpeaker);previousSpeaker=showPending?null:part.speaker;
    if(row!==position)panel.insertBefore(row,position);
    position=row.nextElementSibling;
  }
  for(const row of oldRows.values())row.remove();
}
function updateLiveText(text, segments) {
  liveLaneSegments=segments||[];
  window.recordingView.update(liveLaneSegments, transcriber);
  segments=liveLaneSegments;
  const panel=$('liveText');
  panel.classList.toggle('has-speakers', (window.isRecordingActive()&&activeDiarization) || (segments || []).some(part=>part.speaker));
  const atBottom=panel.scrollHeight-panel.clientHeight-panel.scrollTop<60;
  const oldTop=panel.scrollTop, panelTop=atBottom ? 0 : panel.getBoundingClientRect().top;
  let anchor=null, anchorOffset=0;
  if(!atBottom){for(const row of panel.children){const rect=row.getBoundingClientRect();if(rect.bottom>panelTop){anchor=row;anchorOffset=rect.top-panelTop;break;}}}
  const paragraphs=liveParagraphs(segments), hasSpeakers=panel.classList.contains('has-speakers');
  // 区分说话人时，正文只放已经确定是谁、而且是最终结果的话；还没确定的（未分人原文、「某人 · 待确认」、识别中的中间结果）
  // 都放到下方「未确认说话人」，认出、定稿后自动回到正文，不和确定的对话混在一起。先按句拆开再拼段，免得一句没定稿把整段拖进未确认。
  // 一个人都还没确定时正文是空的，「未确认」框撑满正文的位置，读起来不挤。手机屏幕矮，保持混排。
  const split=hasSpeakers&&window.isRecordingActive()&&window.fourhzProfile?.client!=='mobile';
  const confirmed=part=>!!part.speaker&&!part.raw&&(part.final!==false||window.showInterimInMain?.());  // 识别中的话按「正文显示识别中的话」开关
  const mainParts=split?liveParagraphs((segments||[]).filter(confirmed)):paragraphs;
  paintRows(panel,mainParts,hasSpeakers);
  const pending=split?liveParagraphs((segments||[]).filter(part=>!confirmed(part)&&part.text)):[];
  const alone=split&&!mainParts.length&&$('recordSpeakerColumns')?.hidden!==false;  // 分栏视图里不撑满（分栏占正文位置）
  paintRows($('unassignedRows'),alone?pending.slice(-40):pending.slice(-6),true);
  $('unassignedText').hidden=!pending.length;
  $('unassignedText').classList.toggle('fill',alone);
  $('unassignedRows').scrollTop=$('unassignedRows').scrollHeight;
  if(atBottom){$('followLatest').hidden=true;panel.scrollTop=panel.scrollHeight;}
  else{panel.scrollTop=anchor?.isConnected ? oldTop+(anchor.getBoundingClientRect().top-panelTop-anchorOffset) : oldTop;$('followLatest').hidden=false;}
}
function date(t) { return new Date(t).toLocaleString('zh-CN', {year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit'}); }
function timestamp(ms) { return new Date(ms).toLocaleString('zh-CN', {year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false}); }
window.speakerName=part=>speakerDisplay(speakerKey(part.speaker),part.speakerName||formatSpeakerLabel(part.speaker));
window.showNotice=(message,level='info')=>showMessage(message,level);
function duration(ms) { const n = Math.floor(ms/1000); return `${String(Math.floor(n/60)).padStart(2,'0')}:${String(n%60).padStart(2,'0')}`; }
// 页面顶部提示条。级别由调用方显式给出：
// - info：普通结果（已保存、认出了谁），3 秒后收起；录音中也短暂显示。
// - warn：需要知道但不是错误（录音已恢复、空间不多、设备没接上），常驻到下一条提示。
// - error：错误，常驻，并带恢复动作 {label, run}；没有恢复动作时给「关闭」。
// 第二个参数仍兼容旧的布尔值（true = 错误并显示「配置多人会议」）。
let messageTimer=null;
function showMessage(text, level = 'info', action = null) {
  clearTimeout(messageTimer);
  if (level === true) { level = 'error'; action = {setup: true}; }
  if (level === false || !level) level = 'info';
  const message = $('message'), button = $('messageAction');
  const persistent = !!text && level !== 'info';
  message.textContent = text;
  message.dataset.level = text ? level : '';
  message.toggleAttribute('data-problem', persistent);
  message.toggleAttribute('data-transient', !persistent && !!text && window.isRecordingActive());
  $('meetingSetup').hidden = !(text && action?.setup);
  button.hidden = !(text && level === 'error' && !action?.setup);
  button.textContent = action?.label || '关闭';
  button.onclick = () => { if (action?.run) action.run(); else showMessage(''); };
  if (text && !persistent) messageTimer = setTimeout(() => { message.textContent = ''; message.removeAttribute('data-transient'); message.dataset.level = ''; }, window.isRecordingActive() ? 5000 : 3000);
}
// 转写服务发来的状态文字（meeting-transcriber.js 的 onStatus）没有级别，这里按内容判定；其他调用方都显式传级别。
// 原来按出错字样判为常驻的仍是 error；需要用户动手处理的提醒（靠近麦克风、没声音）改为常驻的 warn。
const STATUS_PROBLEM=/失败|无法|中断|错误|超时|未设置|不识别|不可用|不支持|较慢|停止|缺少|连接不上|返回格式|没有录到/, STATUS_HINT=/还认不出|攒不够|没收到声音|还没听到/;
function statusLevel(text){return STATUS_PROBLEM.test(text)?'error':STATUS_HINT.test(text)?'warn':'info';}
// danger=false 时确认按钮用普通主按钮样式（如「开始转写」），默认是删除类操作的红色。
function confirmRecordingAction(title, explanation, action, danger = true) {
  const dialog = $('confirmDialog');
  if (dialog.open) return Promise.resolve(false);
  $('confirmTitle').textContent = title;
  $('confirmText').textContent = explanation;
  $('confirmButton').textContent = action;
  $('confirmButton').className = danger ? 'danger' : 'save';
  dialog.returnValue = '';
  dialog.showModal();
  return new Promise(resolve => dialog.addEventListener('close', () => {
    resolve(dialog.returnValue === 'confirm');
  }, { once: true }));
}
// 全站统一的二次确认（#confirmDialog），不用浏览器自带的 window.confirm。
window.confirmAction = confirmRecordingAction;
// 录音设备：录音页上的麦克风按钮，像会议软件一样直接选；选择只存本机，空为系统默认。选的设备没连着时按系统默认录音并提示。
window.micAudio=(processing=false,id=micDevices.device())=>({
  ...(id?{deviceId:{exact:id}}:{}), echoCancellation:!!processing,
  noiseSuppression:!!processing, autoGainControl:!!processing
});
window.openMic=async(processing=false)=>{
  try{return await navigator.mediaDevices.getUserMedia({audio:window.micAudio(processing)});}
  catch(e){if(!micDevices.device()||!['OverconstrainedError','NotFoundError'].includes(e.name))throw e;showMessage('选的录音设备没有连接，这次用系统默认麦克风。','warn');return navigator.mediaDevices.getUserMedia({audio:window.micAudio(processing,'')});}
};

// All recording consumers keep this output track for the lifetime of the session.
// Changing the upstream source leaves the recorder and speaker session alive.
let recordingMic = null, micRequest = 0;
async function startRecordingMic(input) {
  let context;
  try {
    context = new AudioContext();
    const source = context.createMediaStreamSource(input);
    const output = context.createMediaStreamDestination();
    output.channelCount = input.getAudioTracks()[0].getSettings().channelCount || 1;
    source.connect(output);
    await context.resume();
    recordingMic = {context, source, input, output};
    micGuard.start();
    return output.stream;
  } catch (error) {
    input.getTracks().forEach(track => track.stop());
    context?.close().catch(()=>{});
    throw error;
  }
}
// 导入的音频按原速播放成一路音频流，接进和麦克风完全相同的录音、转写链路：多人会议服务按实时处理，
// 导入的录音也要和它一样长的时间。播完自动结束并保存。最长 2 小时（整段解码在内存里）。
const IMPORT_MAX_SECONDS = 2 * 3600;
let importSession = null;
async function startImportStream(file) {
  const context = new AudioContext({sampleRate: 16000});
  try {
    const buffer = await context.decodeAudioData(await file.arrayBuffer());
    if (buffer.duration < 1) throw Object.assign(new Error('录音太短（不到 1 秒），换一个文件试试。'), {code: 'import_short'});
    if (buffer.duration > IMPORT_MAX_SECONDS) throw Object.assign(new Error('录音超过 2 小时，请先剪短再导入。'), {code: 'import_long'});
    const source = context.createBufferSource(), output = context.createMediaStreamDestination();
    source.buffer = buffer; source.connect(output);
    await context.resume();
    source.start();
    importSession = {context, source, output, duration: buffer.duration, startedAt: context.currentTime};
    // 播完自动结束：和点「保存」一样收尾（等最后几句的转写）。
    source.onended = () => { if (importSession?.source === source && window.isRecordingActive() && !saving) $('stop').click(); };
    recordingMic = {context, source, input: output.stream, output, imported: true};
    return output.stream;
  } catch (error) {
    context.close().catch(() => {});
    if (error.code) throw error;
    throw Object.assign(new Error('这个文件读不出来，换一个试试。'), {code: 'import_decode'});
  }
}
function importProgress() {
  if (!importSession) return '';
  const done = Math.min(importSession.duration, importSession.context.currentTime - importSession.startedAt);
  return `${duration(done * 1000)} / ${duration(importSession.duration * 1000)}`;
}
// 录音中麦克风断开、被静音或音频处理被系统打断时自动接回（recording/mic-guard.js）。接回 = 重新打开同一个麦克风，
// 接到原来的音频处理上：录音、转写都用同一路输出，不用重启。选的麦克风不在了就用系统默认（openMic 会提示）。
async function reconnectRecordingMic() {
  const session = recordingMic;
  if (!session || saving || !window.isRecordingActive()) return false;
  let next;
  try { next = await window.openMic(); } catch { return false; }
  if (session !== recordingMic || saving || !window.isRecordingActive()) { next.getTracks().forEach(track => track.stop()); return false; }
  try {
    if (session.context.state !== 'running') await session.context.resume();
    const source = session.context.createMediaStreamSource(next);
    source.connect(session.output);
    try { session.source.disconnect(); } catch {}
    session.input.getTracks().forEach(track => track.stop());
    session.source = source;
    session.input = next;
  } catch { next.getTracks().forEach(track => track.stop()); return false; }
  // 转写自己的音频处理也恢复一下（同样可能被系统打断）。
  try { if (transcriber?.context && transcriber.context.state !== 'running' && transcriber.context.state !== 'closed') await transcriber.context.resume(); } catch {}
  window.dispatchEvent(new Event('mic-device-selection'));
  return session.context.state === 'running';
}
const micGuard = window.createMicGuard({
  mic: () => recordingMic,
  reconnect: reconnectRecordingMic,
  paused: () => document.body.classList.contains('recording-paused'),
  report: (text, problem) => showMessage(text, problem ? 'error' : 'info'),
});
window.micGuard = micGuard;
window.recordingMicTrack = () => recordingMic?.input.getAudioTracks()[0] || null;
function releaseRecordingMic() {
  micGuard.stop();
  if (importSession) { try { importSession.source.onended = null; importSession.source.stop(); } catch {} importSession = null; }
  const mic = recordingMic;
  if (!mic) return;
  recordingMic = null;
  window.dispatchEvent(new Event('mic-device-selection'));
  mic.source.disconnect();
  mic.input.getTracks().forEach(track=>track.stop());
  mic.output.stream.getTracks().forEach(track=>track.stop());
  mic.context.close().catch(()=>{});
}
window.selectMic = async mic => {
  const session = recordingMic, request = ++micRequest;
  if (document.body.classList.contains('starting') || saving) throw new Error('录音正在启动或结束，请稍后再选。');
  if (session) {
    let next;
    try {
      next = await navigator.mediaDevices.getUserMedia({audio:window.micAudio(false,mic.deviceId)});
      if (request !== micRequest || session !== recordingMic || saving || !window.isRecordingActive())
        throw new Error('录音状态已更新，请重新选择麦克风。');
      const source = session.context.createMediaStreamSource(next);
      source.connect(session.output);
      session.source.disconnect();
      session.input.getTracks().forEach(track=>track.stop());
      session.source = source;
      session.input = next;
    } catch (error) {
      next?.getTracks().forEach(track=>track.stop());
      throw new Error('未切换麦克风，请检查设备连接与权限。');
    }
  }
  micDevices.remember(mic);
};
const closeMicMenu = micDevices.mount($('micButton'), $('micMenu'), window.selectMic, showMessage);
function notifyNativeRecording(active,elapsed='00:00'){try{window.webkit?.messageHandlers?.recordingStatus?.postMessage({active,elapsed,recordingPageVisible:!$('home').hidden});}catch(e){}}
const pageTitles = {
  home: '开始会议', history: '会议', settingsPage: '我的',
  personPage: '人物详情', detail: '会议详情',
};
const pageTabs = {
  home: 'homeNav', history: 'historyNav', settingsPage: 'settingsNav',
  personPage: 'historyNav', detail: 'historyNav',
};
// 系统返回键 / 返回手势：进入子页面（录音详情、人物）时记一条浏览历史，返回时回到记忆列表，
// 而不是直接离开网页（手机上最常用的返回方式）。回到一级页面时把这条历史退掉，免得之后要多按一次返回。
const SUB_PAGES = { detail: 'back', personPage: 'personBack' };
let subPageEntry = false, skipNextPop = false;
window.addEventListener('popstate', () => {
  if (skipNextPop) { skipNextPop = false; return; }
  if (!subPageEntry) return;
  subPageEntry = false;
  const back = SUB_PAGES[document.body.dataset.page];
  if (back) $(back).click();
});
function showPage(name) {
  const changed = document.body.dataset.page !== name;
  if (name in SUB_PAGES && !subPageEntry) { history.pushState({ fourhzSub: name }, ''); subPageEntry = true; }
  else if (!(name in SUB_PAGES) && subPageEntry) { subPageEntry = false; skipNextPop = true; history.back(); }
  if (name !== 'detail') $('player').pause();
  closeMicMenu();
  for (const page of Object.keys(pageTitles)) $(page).hidden = page !== name;
  for (const id of ['homeNav', 'historyNav', 'settingsNav']) {
    const active = id === pageTabs[name];
    $(id).classList.toggle('active', active);
    if (active) $(id).setAttribute('aria-current', 'page');
    else $(id).removeAttribute('aria-current');
  }
  document.body.dataset.page = name;
  $('pageTitle').textContent = pageTitles[name];
  $('pageTitle').classList.toggle('sr-only', name !== 'home');
  if (window.isRecordingActive()) notifyNativeRecording(true, duration(recordingElapsed()));
  if (changed) window.scrollTo(0, 0);
  if (!window.isRecordingActive()) showMessage('');
}
function makeList(target, items, emptyText) {
  target.replaceChildren();
  if (!items.length) { const empty=document.createElement('div'); empty.className='empty'; empty.textContent=emptyText; target.append(empty); return; }
  for (const item of items) {
    const row=document.createElement('div'); row.className='item';
    const icon=document.createElement('div'); icon.className='item-icon'; icon.textContent='♫';
    const info=document.createElement('div'); info.className='item-info';
    const title=document.createElement('div'); title.className='item-title'; title.textContent=item.name;
    const meta=document.createElement('div'); meta.className='item-meta'; meta.textContent=`${date(item.created)}  ·  ${duration(item.duration)}`;
    const open=document.createElement('button'); open.className='open'; open.textContent='查看  →'; open.setAttribute('aria-label',`查看 ${item.name}`); open.onclick=async()=>{try{const latest=await request(database.transaction('recordings').objectStore('recordings').get(item.id));if(latest){window.activeMemoryTopic=null;openDetail(latest);}else {await render();showMessage('该录音已不存在。','warn');}}catch(e){showMessage('无法打开录音，请重试。','error');}};
    info.append(title,meta); row.append(icon,info,open); target.append(row);
  }
}
async function render() { const items=await records(); if(window.renderMemories) window.renderMemories(items); else makeList($('all'),items,'还没有录音'); }
function renderDetailTranscript(item) {
  const container=$('detailTranscript'), filters=$('speakerFilters');
  renderDetailLanes(item);
  const segments=Array.isArray(item.segments)?item.segments.filter(x=>x && typeof x.text==='string' && x.text):[];
  container.classList.toggle('has-speakers',segments.some(part=>part.speaker));
  const speakers=[...new Set(segments.map(x=>x.speaker || 'unknown'))];
  if(historySpeaker!=='all' && !speakers.includes(historySpeaker))historySpeaker='all';
  filters.replaceChildren(); filters.hidden=speakers.length<2;
  if(!filters.hidden){for(const key of ['all',...speakers]){const button=document.createElement('button');button.type='button';button.textContent=key==='all'?'全部正文':key==='unknown'?'未区分':speakerDisplay(speakerKey(key),segments.find(x=>x.speaker===key&&x.speakerName)?.speakerName||formatSpeakerLabel(key),item.speakerNames||{});button.setAttribute('aria-pressed',String(historySpeaker===key));button.onclick=()=>{historySpeaker=key;renderDetailTranscript(item);};filters.append(button);}}
  container.replaceChildren();
  if(!segments.length){container.textContent=(item.transcript || '').replace(/(^|\n)说话人 (UNKNOWN(?:\s*#\s*|\s*[_-]\s*|\s+)?\d*)：/gi,(_,prefix,label)=>prefix+formatSpeakerLabel(label)+'：') || '暂无转写文字';return;}
  let previousSpeaker=null;
  for(const part of segments){if(historySpeaker!=='all' && (part.speaker || 'unknown')!==historySpeaker)continue;const row=document.createElement('div');row.className='history-segment';if(part.speaker&&part.speaker===previousSpeaker&&!segmentEditing)row.classList.add('continued');previousSpeaker=part.speaker||null;if(part.speaker){const tag=document.createElement('span');tag.className='speaker-tag';const person=window.peopleMemory?.personAt(item.id,part);tag.textContent=window.peopleMemory?window.peopleMemory.nameIn(item,part):speakerDisplay(speakerKey(part.speaker),part.speakerName||formatSpeakerLabel(part.speaker),item.speakerNames||{});tag.title=tag.textContent;if(person){tag.classList.add('speaker-link');tag.classList.toggle('speaker-focus',person.id===window.detailFocusPerson);tag.tabIndex=0;tag.setAttribute('role','button');tag.title=`查看「${person.name||'未命名说话人'}」的人物记忆`;tag.onclick=()=>window.peopleMemory.open(person.id);tag.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();tag.click();}};}row.append(tag);}const body=document.createElement('span');body.className='history-text';body.textContent=part.text;row.append(body);if(segmentEditing&&item.speakers&&part.speaker)row.append(segmentMover(item,part));container.append(row);}
}
// 逐句调整归属：分人把两个人混在一起时，把某几句改到别的说话人或新开一个说话人。
let segmentEditing=false;
let speakerMergeMode=false;
function segmentMover(item,part){
  const select=document.createElement('select');select.className='segment-mover';select.setAttribute('aria-label','这句话的说话人');
  for(const label of Object.keys(item.speakers).sort((a,b)=>a.localeCompare(b,undefined,{numeric:true}))){const o=document.createElement('option');o.value=label;o.textContent=window.peopleMemory.nameIn(item,{...part,speaker:label,speakerName:item.speakers[label].from?.name||''});select.append(o);}
  const fresh=document.createElement('option');fresh.value='new';fresh.textContent='新说话人';select.append(fresh);select.value=part.speaker;
  select.onchange=async()=>{select.disabled=true;$('detailSpeakerStatus').textContent='正在调整…';try{await window.peopleMemory.moveSegment(item.id,item.segments.indexOf(part),select.value);await refreshDetail(item.id);$('detailSpeakerStatus').textContent='已调整这句话的说话人。';}catch(e){select.disabled=false;$('detailSpeakerStatus').textContent='调整失败，请重试。';}};
  return select;
}
$('segmentEditToggle').onclick=()=>{segmentEditing=!segmentEditing;$('segmentEditToggle').setAttribute('aria-pressed',String(segmentEditing));if(selected)renderDetailTranscript(selected);};
async function refreshDetail(id){const latest=await request(database.transaction('recordings').objectStore('recordings').get(id));if(latest&&selected?.id===id&&!$('detail').hidden){selected=latest;renderDetailTranscript(latest);window.renderMemoryDetail?.(latest);await renderDetailSpeakers(latest);}}
// 用配置的大模型从转写里认出还没有名字的说话人（name-finder.js）：会后自动补一次，录音详情里也可手动重新识别。
async function recordingNameTargets(item){
  const first=new Map();for(const s of item.segments||[])if(s?.speaker&&s.text&&!first.has(s.speaker))first.set(s.speaker,s);
  return [...first].filter(([label,s])=>(window.peopleMemory?window.peopleMemory.nameIn(item,s):s.speakerName||formatSpeakerLabel(label))===formatSpeakerLabel(label)).map(([label])=>label);
}
async function findRecordingNames(item,min=0.7){
  const targets=await recordingNameTargets(item);if(!targets.length)return {targets,found:[]};
  const lines=(item.segments||[]).filter(s=>s?.text&&s.speaker).map((s,i)=>({n:i+1,speaker:String(s.speaker),text:s.text}));
  let known=[];try{known=[...new Set((await window.peopleMemory.all()).map(p=>p.name).filter(Boolean))].slice(0,60);}catch(e){}
  return {targets,found:await window.nameFinder.find(lines,{targets,known,min})};
}
async function autoNameRecording(id){
  if(!window.nameFinder?.settings()||!window.peopleMemory)return;
  try{
    const item=await request(database.transaction('recordings').objectStore('recordings').get(id));if(!item)return;
    const {found}=await findRecordingNames(item,0.8);
    const applied=await window.peopleMemory.nameRecordingSpeakers(id,found);
    if(applied.length)showMessage(`已从发言认出 ${applied.map(p=>`「${p.name}」`).join('、')}，可在录音详情「整理说话人」中修改。`);
  }catch(e){}
}
let speakerNameProposals=null;
function renderNameProposals(item){
  const box=$('speakerNameProposals');if(!box)return;box.replaceChildren();
  const state=speakerNameProposals?.id===item.id?speakerNameProposals:null;box.hidden=!state;if(!state)return;
  if(!state.found.length){const p=document.createElement('p');p.className='detail-speaker-lines';p.textContent=state.targets.length?'没有找到能确定的姓名依据。可以请对方做个自我介绍，或在下方手动选择人物。':'所有说话人都已有名字。';box.append(p);return;}
  const list=document.createElement('div');list.className='name-proposal-list';
  for(const p of state.found){
    const row=document.createElement('label');row.className='name-proposal';
    const check=document.createElement('input');check.type='checkbox';check.checked=true;check.value=p.speaker;
    const text=document.createElement('span');const title=document.createElement('strong');title.textContent=`${formatSpeakerLabel(p.speaker)} → ${p.name}`;
    const why=document.createElement('small');why.textContent=`${p.basis==='self'?'自我介绍':p.basis==='addressed'?'被点名后接话':'与已知人物读音相近'}：「${p.evidence}」`;
    text.append(title,why);row.append(check,text);list.append(row);
  }
  const actions=document.createElement('div');actions.className='memory-summary-actions';
  const apply=document.createElement('button');apply.type='button';apply.className='primary';apply.textContent='采用所选';
  const cancel=document.createElement('button');cancel.type='button';cancel.className='quiet';cancel.textContent='不采用';
  cancel.onclick=()=>{speakerNameProposals=null;renderNameProposals(item);};
  apply.onclick=async()=>{
    const chosen=new Set([...list.querySelectorAll('input:checked')].map(x=>x.value)),picked=state.found.filter(p=>chosen.has(p.speaker));
    if(!picked.length){$('detailSpeakerStatus').textContent='请至少选择一项。';return;}
    apply.disabled=cancel.disabled=true;$('detailSpeakerStatus').textContent='正在保存姓名…';
    try{const applied=await window.peopleMemory.nameRecordingSpeakers(item.id,picked);speakerNameProposals=null;await refreshDetail(item.id);renderNameProposals(selected);$('detailSpeakerStatus').textContent=applied.length?`已更新 ${applied.length} 位说话人的名字。`:'这些说话人已有名字，未改动。';}
    catch(e){apply.disabled=cancel.disabled=false;$('detailSpeakerStatus').textContent='保存失败，请重试。';}
  };
  actions.append(apply,cancel);box.append(list,actions);
}
// 核对说话人：会议录音里每个说话人链到哪位人物，可改为已有人物、新建人物或不保存；人物记忆随之重新推导。
let speakerSampleUrls=[];
async function renderDetailSpeakers(item){
  const panel=$('detailSpeakers'),rows=$('detailSpeakerRows');
  const labels=[...new Set((item.segments||[]).map(part=>part?.speaker).filter(Boolean))];
  const stored={...(item.speakers||{})};
  for(const label of labels)if(!stored[label])stored[label]={personId:null,from:{}};
  const speakers=Object.entries(stored);
  speakerSampleUrls.forEach(url=>URL.revokeObjectURL(url));speakerSampleUrls=[];rows.replaceChildren();panel.hidden=!speakers.length||!window.peopleMemory;
  if(panel.hidden)return;
  panel.querySelector('h3').textContent='整理说话人';
  const hint=panel.querySelector('.detail-speakers-hint');
  if(hint)hint.textContent='合并同一个人的多个标签，或逐句调整归属。原声不变，整理结果只更新本地这条录音。';
  const segmentButton=$('segmentEditToggle');
  let actions=panel.querySelector('.memory-summary-actions');
  if(!actions){actions=document.createElement('div');actions.className='memory-summary-actions';segmentButton.parentNode.insertBefore(actions,segmentButton);actions.append(segmentButton);}
  let mergeButton=$('speakerMergeToggle');
  if(!mergeButton){mergeButton=document.createElement('button');mergeButton.id='speakerMergeToggle';mergeButton.type='button';mergeButton.className='secondary';mergeButton.textContent='合并标签';mergeButton.onclick=()=>{speakerMergeMode=!speakerMergeMode;mergeButton.setAttribute('aria-pressed',String(speakerMergeMode));renderDetailSpeakers(item);};actions.prepend(mergeButton);}
  mergeButton.hidden=speakers.length<2;
  let nameButton=$('speakerNameFind');
  if(!nameButton){nameButton=document.createElement('button');nameButton.id='speakerNameFind';nameButton.type='button';nameButton.className='secondary';nameButton.textContent='识别姓名';actions.prepend(nameButton);
    const box=document.createElement('div');box.id='speakerNameProposals';box.className='name-proposals';box.hidden=true;actions.after(box);}
  nameButton.hidden=!window.nameFinder;
  nameButton.onclick=async()=>{
    if(!window.nameFinder.settings()){$('detailSpeakerStatus').textContent='请先在「我的 → 服务与密钥 → 大模型」填写地址和模型。';return;}
    nameButton.disabled=true;$('detailSpeakerStatus').textContent='正在从发言里识别姓名…';
    try{const result=await findRecordingNames(item);if(selected?.id!==item.id)return;speakerNameProposals={id:item.id,...result};renderNameProposals(item);$('detailSpeakerStatus').textContent=result.found.length?`找到 ${result.found.length} 个姓名，确认后保存。`:'';}
    catch(e){$('detailSpeakerStatus').textContent=`${e.message||'识别失败'}，请稍后重试。`;}
    finally{nameButton.disabled=false;}
  };
  renderNameProposals(item);
  mergeButton.setAttribute('aria-pressed',String(speakerMergeMode));
  let people=[];try{people=await window.peopleMemory.all();}catch(e){$('detailSpeakerStatus').textContent='人物记忆读取失败。';return;}
  if(selected?.id!==item.id)return;
  for(const [label,link] of speakers.sort((a,b)=>a[0].localeCompare(b[0],undefined,{numeric:true}))){
    const row=document.createElement('div');row.className='detail-speaker';
    const head=document.createElement('strong');head.textContent=formatSpeakerLabel(label)+(link.from?.name?` · 识别为「${link.from.name}」`:'');
    const lines=document.createElement('p');lines.className='detail-speaker-lines';lines.textContent=(item.segments||[]).filter(s=>s.speaker===label&&s.text).slice(0,2).map(s=>s.text).join(' / ')||'无发言';
    const select=document.createElement('select');select.setAttribute('aria-label',`${formatSpeakerLabel(label)} 对应的人物`);
    const option=(value,text)=>{const o=document.createElement('option');o.value=value;o.textContent=text;select.append(o);};
    option('','不保存到人物记忆');for(const person of people)option(person.id,person.name||'未命名说话人');option('new','新建人物');
    select.value=link.personId&&people.some(p=>p.id===link.personId)?link.personId:'';
    select.onchange=async()=>{select.disabled=true;$('detailSpeakerStatus').textContent='正在更新人物记忆…';try{await window.peopleMemory.relink(item.id,label,select.value||null);await refreshDetail(item.id);$('detailSpeakerStatus').textContent='已更新人物记忆。';}catch(e){select.disabled=false;$('detailSpeakerStatus').textContent='更新失败，请重试。';}};
    row.append(head,lines);
    if(link.from?.audio instanceof Blob){const audio=document.createElement('audio');audio.controls=true;audio.preload='none';const url=URL.createObjectURL(link.from.audio);speakerSampleUrls.push(url);audio.src=url;row.append(audio);}
    row.append(select);
    if(speakerMergeMode){
      const mergeBox=document.createElement('div');mergeBox.className='detail-speaker-merge';
      const mergeLabel=document.createElement('span');mergeLabel.textContent='合并到';
      const mergeSelect=document.createElement('select');mergeSelect.setAttribute('aria-label',`${formatSpeakerLabel(label)} 合并到`);
      for(const [otherLabel,otherLink] of speakers){
        if(otherLabel===label)continue;
        const other=document.createElement('option');other.value=otherLabel;
        const otherName=window.peopleMemory.nameIn(item,{speaker:otherLabel,speakerName:otherLink.from?.name||''});
        other.textContent=otherName||formatSpeakerLabel(otherLabel);mergeSelect.append(other);
      }
      const mergeButton=document.createElement('button');mergeButton.type='button';mergeButton.className='quiet';mergeButton.textContent='合并';
      mergeButton.onclick=async()=>{
        const target=mergeSelect.value;if(!target)return;
        const targetName=window.peopleMemory.nameIn(item,{speaker:target,speakerName:stored[target]?.from?.name||''});
        const sourceName=window.peopleMemory.nameIn(item,{speaker:label,speakerName:link.from?.name||''});
        if(!await confirmRecordingAction('合并说话人',`将「${sourceName||formatSpeakerLabel(label)}」的全部发言并入「${targetName||formatSpeakerLabel(target)}」，原音不会改变。`,'合并'))return;
        mergeButton.disabled=true;mergeSelect.disabled=true;$('detailSpeakerStatus').textContent='正在合并说话人…';
        try{
          const changed=await window.peopleMemory.mergeRecordingSpeakers(item.id,label,target);
          if(!changed)throw new Error('没有可合并的发言');
          await refreshDetail(item.id);$('detailSpeakerStatus').textContent=`已将「${sourceName||formatSpeakerLabel(label)}」合并到「${targetName||formatSpeakerLabel(target)}」。`;
        }catch(error){mergeButton.disabled=false;mergeSelect.disabled=false;$('detailSpeakerStatus').textContent=error.message||'合并失败，请重试。';}
      };
      mergeBox.append(mergeLabel,mergeSelect,mergeButton);row.append(mergeBox);
    }
    rows.append(row);
  }
}
function openDetail(item, memoryTopic=null, focusPerson=null) { window.detailFocusPerson=focusPerson; window.activeMemoryTopic=memoryTopic; selected=item; historySpeaker='all'; if(playerUrl) URL.revokeObjectURL(playerUrl); playerUrl=item.audio instanceof Blob?URL.createObjectURL(item.audio):null; $('player').hidden=!playerUrl; $('download').hidden=!playerUrl;if(playerUrl)$('player').src=playerUrl;else $('player').removeAttribute('src'); $('detailTitle').textContent=item.name; $('detailMeta').textContent=`${date(item.created)}  ·  ${duration(item.duration)}`; segmentEditing=false;speakerMergeMode=false;speakerNameProposals=null;$('segmentEditToggle').setAttribute('aria-pressed','false');renderDetailTranscript(item);$('detailSpeakerStatus').textContent='';renderDetailSpeakers(item); window.renderMemoryDetail?.(item); $('detailStatus').textContent=item.transcriptStatus || '本次录音未开启实时转写'; showPage('detail'); }
async function begin(file=null) {
  if (saving || document.body.classList.contains('starting') || (recorder && recorder.state !== 'inactive')) return;
  // 「不限制」（0）时不给会议服务设上限。
  const chosenLimit=Number($('speakerLimit').value), speakerLimit=chosenLimit>=1&&chosenLimit<=8?chosenLimit:null;
  $('start').disabled=true; showMessage('');
  document.body.classList.add('starting');
  $('recordState').textContent=file?'正在读取导入的录音':'正在打开麦克风';
  try {
    if (!navigator.mediaDevices || !window.MediaRecorder) throw new Error('当前浏览器不支持录音，请使用最新版 Chrome 或 Edge。');
    stream=file?await startImportStream(file):await startRecordingMic(await window.openMic()); if(file&&!$('recordName').value.trim())$('recordName').value=file.name.replace(/\.[^.]+$/,''); activeDiarization=$('transcribe').checked; liveSpeakerNames=Object.create(null); liveSpeakerAssignments=Object.create(null); chunks=[]; transcriber=null; $('liveText').replaceChildren();
    if($('transcribe').checked){ $('recordState').textContent='连接转写服务中'; displayFlow=new TextFlow(segments=>{if(transcriber===instance)updateLiveText('',segments);},{mode:displayMode,interval:displayInterval}); const onText=(text,segments)=>{if(transcriber===instance)displayFlow.update(segments);}, onStatus=text=>{if(transcriber===instance)showMessage(text,statusLevel(text));}; const instance=new MeetingTranscriber(onText,onStatus,speakerLimit); transcriber=instance; instance.onSpeakers=()=>{if(transcriber===instance)window.recordingView.update(liveLaneSegments, instance);};await instance.start(stream); }
    recorder=new MediaRecorder(stream); started=Date.now(); recordingPausedAt=0; recordingPausedTime=0; discardCurrent=false;
    // 草稿建不起来（本地库不可用）时退回到内存里攒、结束时一次写入。
    draft=null;{try{const d=new recordingDraft.Draft(database,{id:crypto.randomUUID(),name:$('recordName').value.trim()||`录音 ${date(started)}`,created:started,mimeType:recorder.mimeType||'audio/webm',duration:0,transcribing:!!transcriber});await d.begin();draft=d;
      d.onFail=e=>showMessage(e?.name==='QuotaExceededError'?'本机存储空间不足，最近的录音没能存下；请清理空间或结束录音。':'录音暂存失败，正在重试；请不要关闭 App。','error');
      d.onRecover=()=>showMessage('录音已恢复正常保存。');
      draftTimer=setInterval(()=>d.flush(draftSnapshot()),DRAFT_INTERVAL);}catch(e){draft=null;}
      warnStorage();}
    wave=new AudioWave(stream,$('waveSvg')); wave.start(); $('wave').hidden=false;
    const currentDraft=draft;
    recorder.ondataavailable=e=>{ if(!e.data.size)return; if(currentDraft)currentDraft.push(e.data); else chunks.push(e.data); };
    recorder.onerror=()=>showMessage('录音发生错误，请结束并检查保存结果。','error');
    const currentTranscriber=transcriber; recorder.onstop=()=>{saving=true;clearInterval(draftTimer);
      if(discardCurrent){if(currentDraft){recordingDraft.discard(database,currentDraft.id).catch(()=>{}).finally(()=>currentDraft.end());draft=null;}
        clearInterval(clock);releaseRecordingMic();
        if(currentTranscriber)currentTranscriber.stop().catch(()=>{});
        chunks=[];resetRecorder(currentTranscriber);
        showMessage('本次录音未保存。');
        return;
      }
      if(currentTranscriber){pendingFinishes.add(currentTranscriber);if(!currentTranscriber.finishPromise)currentTranscriber.finishPromise=currentTranscriber.stop().catch(()=>false);}
      saveRecording(currentTranscriber,currentDraft);
    }; recorder.start(1000);
    $('transcribe').disabled=true;closeMicMenu();window.dispatchEvent(new Event('mic-device-selection'));  // 录音中也能换麦克风（selectMic 不中断录音）
    $('pauseRecording').hidden=!!file; $('micButton').disabled=!!file;
    window.recordingView.start(currentTranscriber,()=>updateLiveText('',liveLaneSegments),
      (id,name)=>editLiveSpeaker(speakerKey(id),name));
    window.recordingView.update(liveLaneSegments,currentTranscriber);
    document.body.classList.add('recording'); document.body.classList.toggle('importing',!!file); $('recordState').textContent=file?'导入转写中':'正在录音'; $('centerTitle').textContent=file?'导入转写中':'正在录音'; $('centerHint').textContent='完成后保存至记录'; $('timer').hidden=false; $('stop').hidden=false; $('discard').hidden=false; $('start').hidden=true; $('importButton').disabled=true;
    $('recordingSettingsNotice').hidden=false;notifyNativeRecording(true);clock=setInterval(()=>{const elapsed=importSession?importProgress():duration(recordingElapsed());$('timer').textContent=elapsed;notifyNativeRecording(true,elapsed);},250);
  } catch(e) { if(draft){clearInterval(draftTimer);const d=draft;draft=null;recordingDraft.discard(database,d.id).catch(()=>{}).finally(()=>d.end());} if(wave){wave.stop();wave=null;$('wave').hidden=true;} if(transcriber){transcriber.stop().catch(()=>{});transcriber=null;} if(displayFlow){displayFlow.clear();displayFlow=null;} releaseRecordingMic(); if(file&&$('recordName').value===file.name.replace(/\.[^.]+$/,''))$('recordName').value=''; showMessage(e.name==='NotAllowedError'?'无法使用麦克风，请在浏览器设置中允许访问后重试。':e.message || '无法启动录音，请检查麦克风后重试。', 'error', e.code === 'meeting_key_missing' ? {setup: true} : {label: '重试', run: () => { showMessage(''); begin(); }}); }
  finally { document.body.classList.remove('starting'); $('start').disabled=false; if(!recorder || recorder.state==='inactive') $('recordState').textContent='准备录音'; }
}
function resetRecorder(currentTranscriber) {
  // 录音结束：下方「未确认说话人」一起清掉（它只在转写更新时刷新，录音停了不会自己消失）。
  $('unassignedText').hidden=true;$('unassignedRows').replaceChildren();
  window.recordingView.stop();
  $('pauseRecording').hidden=true;
  $('pauseRecording').textContent='Ⅱ 暂停';
  document.body.classList.remove('recording-paused');
  closeSpeakerRename();
  liveLaneSegments=[];
  $('liveLanes').replaceChildren();
  $('liveLanes').hidden=true;$('lanesToggle').hidden=true;lanesOpen=true;
  if(transcriber===currentTranscriber){transcriber=null;if(displayFlow){displayFlow.clear();displayFlow=null;}}
  $('liveText').hidden=true;$('liveText').replaceChildren();
  saving=false; $('recordingSettingsNotice').hidden=true;notifyNativeRecording(false); if(wave){wave.stop();wave=null;} $('wave').hidden=true; $('discard').hidden=true; $('discard').disabled=false; $('recordName').disabled=false; $('importButton').disabled=false; $('followLatest').hidden=true; document.body.classList.remove('recording','importing'); $('transcribe').disabled=false;$('micButton').disabled=false;$('defaultTranscribe').disabled=false;$('speakerLimit').disabled=false;
  $('recordState').textContent='准备录音'; $('centerTitle').textContent='点击开始录音'; $('centerHint').textContent='使用麦克风记录声音';
  $('timer').textContent='00:00'; $('timer').hidden=true; $('stop').hidden=true; $('stop').disabled=false; $('stop').textContent='保存'; $('start').hidden=false;
}
function audioExtension(type){if(type.includes('wav'))return '.wav';if(type.includes('mpeg'))return '.mp3';if(type.includes('mp4'))return '.m4a';if(type.includes('ogg'))return '.ogg';return '.webm';}
function retainBackup(audio, drafted=false) {
  const url=URL.createObjectURL(audio); unsavedBackups.add(url);
  const box=document.createElement('div'); box.className='backup'; box.setAttribute('role','alert');
  const text=document.createElement('span'); text.textContent=drafted?'录音保存失败。已录的部分留在本机，下次打开 App 会自动恢复；也可以先下载备份。':'录音保存失败，请先下载备份。';
  const link=document.createElement('a'); link.href=url; link.download='recording'+audioExtension(audio.type); link.textContent='下载音频';
  const dismiss=document.createElement('button'); dismiss.textContent='已备份，关闭提示'; dismiss.onclick=()=>{URL.revokeObjectURL(url);unsavedBackups.delete(url);box.remove();};
  box.append(text,link,dismiss); $('backups').append(box);
}
async function saveRecording(currentTranscriber,currentDraft) {
  clearInterval(clock);
  const end=Date.now();
  releaseRecordingMic();
  // 有草稿时：先把最后几秒写进草稿，再按序拼成完整音频；写不进去的部分直接接在最后。
  let audio;
  if(currentDraft){try{await currentDraft.flush(draftSnapshot());audio=await recordingDraft.assemble(database,currentDraft.id,recorder.mimeType||'audio/webm',currentDraft.pending);}catch(e){audio=new Blob(currentDraft.pending,{type:recorder.mimeType||'audio/webm'});}}
  else audio=new Blob(chunks,{type:recorder.mimeType || 'audio/webm'});
  const item={id:currentDraft?.id||crypto.randomUUID(),name:$('recordName').value.trim() || `录音 ${date(started)}`,created:started,duration:recordingElapsed(end),audio,speakerNames:{...liveSpeakerNames},transcript:currentTranscriber?.text() || '',segments:currentTranscriber?.segments() || [],turns:currentTranscriber?.laneTurns?.() || [],transcriptStatus:currentTranscriber?'转写正在收尾；如已关闭录音页面，结果可能未完成':'本次录音未开启实时转写，原音频已保存'};
  let saved=false;
  try { if(!audio.size) throw new Error('未收到音频'); if(currentDraft)await recordingDraft.commit(database,item,currentDraft.id); else { const tx=database.transaction('recordings','readwrite'); tx.objectStore('recordings').put(item); await done(tx); } saved=true; chunks=[]; }
  catch(e) { if(audio.size)retainBackup(audio, !!currentDraft); }
  finally { currentDraft?.end(); if(draft===currentDraft)draft=null; }
  resetRecorder(currentTranscriber);
  if(saved)$('recordName').value='';
  if (saved) {
    try {
      await render();
      showMessage(currentTranscriber ? '录音已保存，转写正在收尾。' : '录音已保存。');
    } catch { showMessage('录音已保存，会议列表刷新失败。','error',{label:'重新读取',run:()=>$('historyNav').onclick()}); }
  }
  if(currentTranscriber) {
    try {
      const complete=await currentTranscriber.finishPromise;
      if(saved) {
        // 人物和说话人证据先算好，跟转写一起写进同一条记录：含音频的记录在 WebKit 下重复读出再写回会损坏，所以这里不另开一次读改写。
        const people=currentTranscriber.people?currentTranscriber.people().map(person=>({...person,portrait:null,...(liveSpeakerAssignments[person.label]?{knownId:liveSpeakerAssignments[person.label],suspect:null}:{})})):null;
        const unlike=people?people.filter(p=>p.unlike).map(p=>`「${window.peopleMemory?.nameOf(p.knownId)||p.name||formatSpeakerLabel(p.label)}」`):[];
        const speakerEvidence=people?people.filter(p=>p.audio||p.suspect||p.knownId).map(p=>({speaker:p.label,personId:p.knownId||null,registrationAudio:p.audio||null,inferenceAudio:p.audio||null,similarity:p.suspect?.similarity??null,similarText:(currentTranscriber.segments()||[]).filter(s=>String(s.speaker)===String(p.label)).map(s=>s.text).filter(Boolean).join(' ')})):null;
        if(speakerEvidence)item.speakerEvidence=speakerEvidence;
        const tx=database.transaction('recordings','readwrite'), store=tx.objectStore('recordings');
        const existing=await request(store.get(item.id));
        if(existing){existing.transcript=currentTranscriber.text();existing.segments=currentTranscriber.segments();existing.turns=currentTranscriber.laneTurns?.()||[];const voiceprints=currentTranscriber.voiceprints?.();if(voiceprints)existing.voiceprints=voiceprints;const gaps=currentTranscriber.gapNote?.()||'';existing.transcriptStatus=complete?(gaps?`转写完成；${gaps}`:'转写完成'):(gaps||'转写未完成，文字可能不完整');if(speakerEvidence)existing.speakerEvidence=speakerEvidence;store.put(existing);}
        await done(tx);
        if(complete&&existing)window.peopleMemory?.noteHotwords?.(currentTranscriber.sentHotwords,existing.transcript);
        if(people){window.peopleMemory?.saveFromMeeting(people,item).then(async count=>{if(count)showMessage(`已在人物记忆中更新 ${count} 人，分人有误可在录音详情中「整理说话人」。`+(unlike.length?`${unlike.join('、')}这次的声音和以前存的不像，没有拿来更新注册音频。`:''));await autoNameRecording(item.id);if(selected?.id===item.id)refreshDetail(item.id);}).catch(()=>showMessage('录音已保存，但人物记忆保存失败。','error'));}
        if(existing && selected?.id===item.id && !$('detail').hidden){selected=existing;renderDetailTranscript(existing);$('detailStatus').textContent=existing.transcriptStatus;} if(existing)window.scheduleMemoryRefresh?.();
      }
    } catch(e) { if(saved)showMessage('音频已保存，但转写更新失败。','error'); }
    finally { pendingFinishes.delete(currentTranscriber); }
  }
}
let displayMode='realtime',displayInterval=20;
try{const m=localStorage.getItem('fourhz-display-mode'),v=Number(localStorage.getItem('fourhz-display-interval'));if(['realtime','continuous','classic'].includes(m))displayMode=m;if(Number.isInteger(v)&&v>=20&&v<=2000)displayInterval=v;}catch(e){}
document.querySelector(`[name=displayMode][value=${displayMode}]`).checked=true;$('displayInterval').value=displayInterval;
for(const control of document.querySelectorAll('[name=displayMode]'))control.onchange=()=>{displayMode=control.value;try{localStorage.setItem('fourhz-display-mode',displayMode);}catch(e){}if(displayFlow)displayFlow.setMode(displayMode);$('displayStatus').textContent='当前方式已保存，录音文字立即采用此设置。';};
// 设置 → 显示「还没起名的人用意象名」：立即生效，录音中的正文、说话人卡片、分栏一起换。
$('poeticSpeakerNames').checked=poeticSpeakerNames;
// 「正文显示识别中的话」：默认开。开着时已认出说话人的识别中内容放进正文（浅色），关掉后正文只放定稿的话。
let interimInMain=true;try{interimInMain=localStorage.getItem('fourhz-interim-in-main')!=='false';}catch(e){}
window.showInterimInMain=()=>interimInMain;
$('interimInMain').checked=interimInMain;
$('autoHeardName').checked=autoHeardName;
$('autoHeardName').onchange=()=>{autoHeardName=$('autoHeardName').checked;try{localStorage.setItem('fourhz-auto-heard-name',String(autoHeardName));}catch(e){}window.refreshSpeakerNames();};
$('interimInMain').onchange=()=>{interimInMain=$('interimInMain').checked;try{localStorage.setItem('fourhz-interim-in-main',String(interimInMain));}catch(e){}if(displayFlow)displayFlow.emit();};
$('poeticSpeakerNames').onchange=()=>{poeticSpeakerNames=$('poeticSpeakerNames').checked;try{localStorage.setItem('fourhz-poetic-speaker-names',String(poeticSpeakerNames));}catch(e){}
  if(window.isRecordingActive())updateLiveText('',liveLaneSegments);};
$('saveInterval').onclick=()=>{const value=Number($('displayInterval').value);if(!Number.isInteger(value)||value<20||value>2000){$('displayStatus').textContent='请输入 20–2000 毫秒的整数。';return;}displayInterval=value;try{localStorage.setItem('fourhz-display-interval',String(value));}catch(e){}if(displayFlow)displayFlow.setInterval(value);$('displayStatus').textContent='更新间隔已保存。';window.showNotice?.('更新间隔已保存，当前文字显示立即生效。');};
function settingsCategory(name){for(const [category,panel] of [['voice','voicePanel'],['conversation','conversationSettings'],['display','displayPanel'],['device','devicePanel'],['health','healthPanel']]){$(panel).hidden=name!==category;$(category+'Category').classList.toggle('selected',name===category);}}
$('voiceCategory').onclick=()=>settingsCategory('voice');$('conversationCategory').onclick=()=>settingsCategory('conversation');$('displayCategory').onclick=()=>settingsCategory('display');$('healthCategory').onclick=()=>{settingsCategory('health');$('healthRefresh').click();};
let openDevices;
$('deviceCategory').onclick = () => {
  settingsCategory('device');
  openDevices ??= setupBluetooth($('devicePanel'), importAudioFile);
  openDevices();
};
$('settingsToggle').onclick=()=>{
  showPage('settingsPage');
  settingsCategory('voice');
};
$('settingsNav').onclick=()=>showPage('settingsPage');
$('settingsBack').onclick=()=>showPage('home');
const liveTextPanel = $('liveText');
const followLatestButton = $('followLatest');
let liveTextWidth = 0, liveTextHeight = 0;
followLatestButton.onclick = () => {
  followLatestButton.hidden = true;
  liveTextPanel.scrollTop = liveTextPanel.scrollHeight;
};
liveTextPanel.onscroll = () => {
  const {clientWidth, clientHeight, scrollHeight, scrollTop} = liveTextPanel;
  // A resize can emit a scroll event before the observer restores the bottom position.
  if (followLatestButton.hidden && (clientWidth !== liveTextWidth || clientHeight !== liveTextHeight)) return;
  followLatestButton.hidden = scrollHeight - clientHeight - scrollTop < 60;
};
new ResizeObserver(() => {
  liveTextWidth = liveTextPanel.clientWidth;
  liveTextHeight = liveTextPanel.clientHeight;
  if (liveTextHeight && followLatestButton.hidden) liveTextPanel.scrollTop = liveTextPanel.scrollHeight;
}).observe(liveTextPanel);
try{$('transcribe').checked=localStorage.getItem('fourhz-transcribe-default')!=='false';}catch(e){$('transcribe').checked=true;}
$('defaultTranscribe').checked=$('transcribe').checked;
function syncTranscriptionDefault(source){const value=source.checked;$('transcribe').checked=value;$('defaultTranscribe').checked=value;try{localStorage.setItem('fourhz-transcribe-default',String(value));}catch(e){}}
$('transcribe').addEventListener('change',()=>syncTranscriptionDefault($('transcribe')));
$('defaultTranscribe').addEventListener('change',()=>syncTranscriptionDefault($('defaultTranscribe')));
window.setRecordingPaused=async pause=>{
  const button=$('pauseRecording'), current=recorder, context=transcriber?.context;
  const paused=current?.state==='paused';
  if(!window.isRecordingActive()||saving||button.disabled||pause===paused)return;
  button.disabled=true;
  try {
    if(paused){
      // WebKit 里被系统打断的音频处理是 interrupted 而不是 suspended，一样要恢复，否则继续录音后转写一直没声音。
      if(context&&context.state!=='running'&&context.state!=='closed')await context.resume();
      if(recordingMic&&recordingMic.context.state!=='running')await recordingMic.context.resume().catch(()=>{});
      current.resume();
      recordingPausedTime+=Date.now()-recordingPausedAt;
      recordingPausedAt=0;
    }else{
      if(context?.state==='running')await context.suspend();
      current.pause();
      recordingPausedAt=Date.now();
    }
    button.textContent=paused?'Ⅱ 暂停':'▶ 继续';
    document.body.classList.toggle('recording-paused',!paused);
  }catch(e){
    showMessage('录音状态暂时无法切换。','error');
  }finally{
    button.disabled=false;
  }
};
$('pauseRecording').onclick=()=>window.setRecordingPaused(recorder?.state!=='paused');
$('start').onclick=()=>begin();
$('stop').onclick=()=>{if(window.isRecordingActive()&&!saving&&!$('pauseRecording').disabled){ discardCurrent=false; saving=true; $('stop').disabled=true; if(transcriber) { pendingFinishes.add(transcriber); $('recordState').textContent='正在保存录音'; transcriber.finishPromise=transcriber.stop().catch(()=>false); } recorder.stop(); }};
$('discard').onclick=async()=>{
  const current = recorder;
  if (!window.isRecordingActive() || saving || $('pauseRecording').disabled) return;
  if (!await confirmRecordingAction('放弃本次录音？', '本次录音和转写将被丢弃。', '放弃录音')) return;
  if (recorder !== current || !window.isRecordingActive() || saving || $('pauseRecording').disabled) return;
  discardCurrent=true;saving=true;$('stop').disabled=true;$('discard').disabled=true;current.stop();
};
$('importButton').onclick=()=>$('audioFile').click();
// 导入音频：开着「实时转写」且配置了多人会议时，按原速走一遍会议转写（和录音同一条链路）；否则只保存原音频。
async function storeImportedAudio(file){const durationMs=await new Promise(resolve=>{const player=document.createElement('audio'), url=URL.createObjectURL(file);let settled=false;const finish=value=>{if(settled)return;settled=true;clearTimeout(timer);URL.revokeObjectURL(url);resolve(value);};const timer=setTimeout(()=>finish(0),3000);player.onloadedmetadata=()=>finish(Number.isFinite(player.duration)?player.duration*1000:0);player.onerror=()=>finish(0);player.src=url;});const item={id:crypto.randomUUID(),name:file.name,created:Date.now(),duration:durationMs,audio:file,transcript:'',transcriptStatus:'只保存了原音频（导入时没开实时转写）'};const tx=database.transaction('recordings','readwrite');tx.objectStore('recordings').put(item);await done(tx);await render();showMessage('音频已导入，只保存了原音频。');}
$('audioFile').onchange = () => {
  const file = $('audioFile').files[0];
  $('audioFile').value = '';
  if (file) return importAudioFile(file);
};
async function importAudioFile(file) {
  if(!$('transcribe').checked){try{await storeImportedAudio(file);}catch(e){showMessage('导入失败，请检查存储空间后重试。','error');}return;}
  if(!await confirmRecordingAction('导入转写',`「${file.name}」会按原速转写，需要和录音一样长的时间；期间请保持这个页面打开。播完会自动保存。`,'开始转写',false))return;
  // 导入入口在会议列表头部：开始转写时切到「开始会议」页看进度
  if(!window.isRecordingActive())showPage('home');
  await begin(file);
}
$('homeNav').onclick=()=>showPage('home'); $('historyNav').onclick=()=>{showPage('history');render().catch(()=>showMessage('无法读取会议列表。','error',{label:'重试',run:()=>$('historyNav').onclick()}));}; $('back').onclick=()=>{ $('player').pause(); $('historyNav').onclick(); };
$('download').onclick=()=>{if(!selected)return; const a=document.createElement('a'); a.href=playerUrl; const extension=audioExtension(selected.audio.type);a.download=selected.name.toLowerCase().endsWith(extension)?selected.name:selected.name+extension; a.click();};
$('delete').onclick=async()=>{
  const id = selected?.id;
  if (!id || $('delete').disabled) return;
  if (!await confirmRecordingAction('删除录音？', '原音和转写将一并删除，操作无法撤销。', '删除录音')) return;
  if (selected?.id !== id) return;
  $('delete').disabled = true;
  let deleted = false;
  try {
    const tx=database.transaction('recordings','readwrite');
    tx.objectStore('recordings').delete(id);
    await done(tx);
    deleted = true;
    if (selected?.id === id) {
      $('player').pause();
      $('player').removeAttribute('src');
      URL.revokeObjectURL(playerUrl);
      playerUrl=null;
      selected=null;
      showPage('history');
    }
    await render();
    showMessage('录音已删除。');
  } catch (error) {
    showMessage(deleted ? '录音已删除，列表刷新失败。' : '删除失败，请重试。', 'error', deleted ? {label: '重新读取', run: () => $('historyNav').onclick()} : null);
  } finally {
    $('delete').disabled = false;
  }
};
window.addEventListener('beforeunload',e=>{if(saving || pendingFinishes.size || deferredCredentials.size || deferredCredentialFlushing || unsavedBackups.size || (recorder && recorder.state!=='inactive')){e.preventDefault();e.returnValue='';}});
init().catch(()=>{showMessage('无法打开本地音频库，请检查浏览器存储权限后刷新页面。','error',{label:'刷新页面',run:()=>location.reload()});$('start').disabled=true;});
