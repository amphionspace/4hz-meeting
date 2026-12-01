'use strict';
// 人物记忆：保存多人会议中注册好的人（注册音频、名字、热词），仅存于本机，支持增删改查。
(() => {
  const el=id=>document.getElementById(id);
  const dbReady=new Promise((resolve,reject)=>{const r=indexedDB.open('fourhz-people',1);r.onupgradeneeded=()=>r.result.createObjectStore('people',{keyPath:'id'});r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);});
  const request=r=>new Promise((resolve,reject)=>{r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error);});
  const finish=tx=>new Promise((resolve,reject)=>{tx.oncomplete=resolve;tx.onerror=tx.onabort=()=>reject(tx.error);});
  async function all(){const db=await dbReady;return (await request(db.transaction('people').objectStore('people').getAll())).map(withBase).sort((a,b)=>b.updated-a.updated);}
  // WebKit（Mac 版的 WKWebView）里，把上次运行时存下的音频原样写回同一条记录：写入照样成功，但这次运行里这条记录的音频就读不出来了
  //（开会取已知的人、试听、再写这个人都会失败），重启 app 才恢复。所以写回前把记录里的音频都换成内存里的新副本。
  async function fresh(value){
    if(value instanceof Blob)return new Blob([await value.arrayBuffer()],{type:value.type});
    if(Array.isArray(value))return Promise.all(value.map(fresh));
    if(value&&typeof value==='object'){const out={};for(const [k,v] of Object.entries(value))out[k]=await fresh(v);return out;}
    return value;
  }
  // 事务里不能等异步读音频：先在事务外做好副本，事务里重读记录后，把同一位置、大小和类型都对得上的音频换成副本。
  const reuse=(value,copy)=>value instanceof Blob?(copy instanceof Blob&&copy.size===value.size&&copy.type===value.type?copy:value)
    :Array.isArray(value)?value.map((v,i)=>reuse(v,copy?.[i])):value&&typeof value==='object'?Object.fromEntries(Object.entries(value).map(([k,v])=>[k,reuse(v,copy?.[k])])):value;
  async function put(person){const value=await fresh(person),db=await dbReady,tx=db.transaction('people','readwrite');tx.objectStore('people').put(value);await finish(tx);}
  async function remove(id){const db=await dbReady,tx=db.transaction('people','readwrite');tx.objectStore('people').delete(id);await finish(tx);}
  const wav=b64=>new Blob([Uint8Array.from(atob(b64),c=>c.charCodeAt(0))],{type:'audio/wav'});
  const words=text=>[...new Set(String(text||'').split(/[,，、;；\n]/).map(w=>w.trim()).filter(Boolean))];
  const label=person=>person.name||'未命名说话人';
  // 「我」：用户指定人物记忆中哪一位是自己，仅存本机。
  const getMe=()=>{try{return localStorage.getItem('people-me')||'';}catch(e){return '';}};
  // 换了「我」时发 people-me-change 事件。合并时只是换了 id，同一个人，不通知。
  const setMe=(id,silent=false)=>{const was=getMe();try{if(id)localStorage.setItem('people-me',id);else localStorage.removeItem('people-me');}catch(e){}if(!silent&&was!==id)window.dispatchEvent(new Event('people-me-change'));};
  // 某人出现过的会议：录音 + 他在那次录音里的编号。早先保存的人只记了最近一次来源，编号为空时按名字匹配。
  const meetingsOf=person=>person.meetings?.length?person.meetings:person.source?.recordingId?[{recordingId:person.source.recordingId,speaker:''}]:[];
  const owns=(person,m,segment)=>m.speaker?segment.speaker===m.speaker:!!person.name&&segment.speakerName===person.name;
  const joinMeetings=(...lists)=>{const seen=new Set();return lists.flat().filter(m=>{const k=`${m.recordingId}:${m.speaker}`;if(seen.has(k))return false;seen.add(k);return true;});};

  const base64=blob=>new Promise((resolve,reject)=>{const r=new FileReader();r.onload=()=>resolve(String(r.result).split(',')[1]);r.onerror=()=>reject(r.error);r.readAsDataURL(blob);});
  // 开会时交给服务端的已知的人：最近更新的至多 20 位，每人的注册音频按 enrollmentPlan 拼成不超过 30 秒的 wav；
  // 凑不够注册门槛（enrollMin）的人不发（有一位不合格，服务端会整批拒收）。
  async function knownSpeakers(){
    const recordings=await records(),out=[];
    for(const p of await all()){if(out.length>=20)break;const audio=await enrollment(p,linksOf(p.id,recordings));if(audio)out.push({id:p.id,name:p.name||null,hotwords:(p.hotwords||[]).slice(0,20),audio:await base64(audio)});}
    return out;
  }
  // wav 里的 16kHz 单声道 16 位 PCM 数据；不是这种格式时为 null。
  async function pcmOf(blob){
    const buf=await blob.arrayBuffer(),v=new DataView(buf),tag=o=>String.fromCharCode(...new Uint8Array(buf,o,4));
    if(buf.byteLength<12||tag(0)!=='RIFF'||tag(8)!=='WAVE')return null;
    let ok=false;
    for(let o=12;o+8<=buf.byteLength;){
      const size=v.getUint32(o+4,true),body=o+8;
      if(tag(o)==='fmt ')ok=v.getUint16(body,true)===1&&v.getUint16(body+2,true)===1&&v.getUint32(body+4,true)===16000&&v.getUint16(body+14,true)===16;
      else if(tag(o)==='data')return ok?new Uint8Array(buf,body,Math.min(size,buf.byteLength-body)&~1):null;
      o=body+size+(size&1);
    }
    return null;
  }
  // 几段 16kHz 单声道 16 位 PCM 依次接成一个 wav。
  function wavOf(parts){
    const n=parts.reduce((s,p)=>s+p.byteLength,0),head=new DataView(new ArrayBuffer(44)),text=(o,s)=>[...s].forEach((c,i)=>head.setUint8(o+i,c.charCodeAt(0)));
    text(0,'RIFF');head.setUint32(4,36+n,true);text(8,'WAVE');text(12,'fmt ');head.setUint32(16,16,true);head.setUint16(20,1,true);head.setUint16(22,1,true);head.setUint32(24,16000,true);head.setUint32(28,32000,true);head.setUint16(32,2,true);head.setUint16(34,16,true);text(36,'data');head.setUint32(40,n,true);
    return new Blob([head.buffer,...parts],{type:'audio/wav'});
  }
  // 按 enrollmentPlan 把这个人的几段注册音频拼起来，按实际长度再卡一次 30 秒；不到注册门槛为 null。
  async function enrollmentParts(p,choices){
    const parts=new Map(),invalid=new Set();let bytes=0;
    for(const c of enrollmentPlan(p,choices)){
      const data=await pcmOf(c.audio);
      if(!data?.byteLength){invalid.add(c);continue;}
      if(bytes+data.byteLength<=ENROLL_MAX*32000){parts.set(c,data);bytes+=data.byteLength;}
    }
    return {parts,invalid,seconds:bytes/32000};
  }
  async function enrollment(p,links){
    const {parts,seconds}=await enrollmentParts(p,audioChoices(p,links));
    return seconds>=enrollMin()?wavOf([...parts.values()]):null;
  }
  // 全局热词：用户手动维护的词，仅存本机。开会时先放这些，再用各人的热词补足，最多 30 个（服务端上限）。
  const GLOBAL_LIMIT=30;
  const getGlobal=()=>{try{const v=JSON.parse(localStorage.getItem('people-global-hotwords')||'[]');return Array.isArray(v)?v:[];}catch(e){return [];}};
  // 热词激活率：每次完整转写的会议结束后，记下发出的每个词是否在转写文字里出现过（{词:{sent,hit}}，仅存本机）。
  // 来自人物的词发过至少 5 次、出现率低于 10%，视为激活率极低，不再发送，把名额让给别的词；手填的词由用户自己决定，不自动扔。
  const getStats=()=>{try{const v=JSON.parse(localStorage.getItem('people-hotword-stats')||'{}');return v&&typeof v==='object'?v:{};}catch(e){return {};}};
  const lowActivation=s=>!!s&&s.sent>=5&&s.hit/s.sent<0.1;
  function noteHotwords(sent,transcript){
    if(!sent?.length)return;const text=String(transcript||'').toLowerCase(),stats=getStats();
    for(const word of sent){const s=stats[word]||{sent:0,hit:0};s.sent++;if(text.includes(word.toLowerCase()))s.hit++;stats[word]=s;}
    try{localStorage.setItem('people-hotword-stats',JSON.stringify(stats));}catch(e){}
    renderGlobal();
  }
  // 全局热词 = 手填的词 + 人物记忆里所有人的热词（自动汇总）。开会时整份发给服务，对所有人生效；
  // 服务上限 30 个：先放手填的，再按最近更新的人物依次补足；激活率极低的来自人物的词跳过。
  function globalHotwords(people,sceneWords=[]){
    const clean=w=>String(w).trim().slice(0,30),seen=new Map(),stats=getStats();
    for(const word of getGlobal().map(clean).filter(Boolean))if(!seen.has(word))seen.set(word,{word,manual:true,people:[]});
    for(const word of sceneWords)if(!seen.has(word))seen.set(word,{word,manual:true,people:[]});
    for(const p of [...people].sort((a,b)=>(b.updated||0)-(a.updated||0)))for(const word of (p.hotwords||[]).map(clean).filter(Boolean)){
      if(!seen.has(word))seen.set(word,{word,manual:false,people:[]});const entry=seen.get(word);if(p.name&&!entry.people.includes(p.name))entry.people.push(p.name);
    }
    const list=[...seen.values()];let n=0;
    for(const x of list){x.stats=stats[x.word]||null;x.low=!x.manual&&lowActivation(x.stats);x.sent=!x.low&&n<GLOBAL_LIMIT;if(x.sent)n++;}
    return {list,sent:list.filter(x=>x.sent).map(x=>x.word),low:list.filter(x=>x.low).length,dropped:list.filter(x=>!x.low&&!x.sent).length};
  }
  async function meetingHotwords(sceneWords){return globalHotwords(await all(),sceneWords).sent;}
  // 人物记忆按来源推导：人物 = 手动部分 base + 当前所有链接到他的录音说话人带来的内容（录音的 speakers[编号].from，原样保存不改）。
  // 改链接或撤掉一次录音后重新推导，结果与"那次录音从没链接过他"一致，且与操作先后无关。
  // 早先保存的人没有 base：把当时的全部内容当作手动部分（之前的会议已混在一起，无法再按录音拆开）。
  function withBase(p){
    if(p.base)return p;
    return {...p,base:{portrait:p.portrait||null,name:p.name||'',hotwords:p.hotwords||[],audio:p.audio||null,speech:p.speech||0,nameEvidence:p.nameEvidence||null,meetings:meetingsOf(p),source:p.source||null}};
  }
  const emptyBase=b=>!b.keepWithoutAudio&&!b.portrait&&!b.name&&!b.hotwords?.length&&!b.audio&&!b.extra?.some(x=>x.audio)&&!b.meetings?.length;
  // 所有录音里链到某人的说话人，按录音时间排序（时间相同按录音 id、编号），保证推导结果与写入先后无关。
  function linksOf(id,recordings){
    const out=[];
    for(const r of recordings)for(const [speaker,link] of Object.entries(r.speakers||{}))if(link?.personId===id)out.push({recordingId:r.id,recordingName:r.name,created:r.created||0,speaker,from:link.from||{}});
    return out.sort((a,b)=>a.created-b.created||String(a.recordingId).localeCompare(String(b.recordingId))||String(a.speaker).localeCompare(String(b.speaker)));
  }
  // 名字：手填的优先，否则取最近一次有原话依据的名字（本人自我介绍或被点名，如改名后说「我叫张三」），都没有时取最早识别出的名字；热词：手填的在前，再按录音先后取并集；
  // 注册音频的候选：手动部分（含合并进来的人的）和各次录音里这个人的那段，人物页里列出来，开会时按 enrollmentPlan 拼起来用。
  function audioChoices(p,links){
    const b=p.base,out=[];
    if(b.audio)out.push({key:'base',audio:b.audio,speech:b.speech||0,from:'手动添加或早先保存'});
    (b.extra||[]).forEach((x,i)=>{if(x.audio)out.push({key:`extra:${i}`,audio:x.audio,speech:x.speech||0,from:x.from||'合并进来的人物'});});
    // 会上认成他、注册音频却和他不像的那段（from.unlike，见 meeting-transcriber.js people()）不算；改链到别人时照常用。
    for(const l of links){
      const key=`rec:${l.recordingId}:${l.speaker}`;
      if(l.from.audio&&l.from.unlike?.id!==p.id&&!b.removedRecordings?.includes(key))out.push({key,audio:l.from.audio,speech:l.from.speech||0,from:`录音「${l.recordingName||'未命名录音'}」`});
    }
    return out;
  }
  // 放在最前的那段：用户指定过的还在就用它；否则取语音最长的一段，一样长时取较早的。
  function chosenAudio(p,choices){
    let best=choices.find(c=>c.key===p.base.pick)||null;
    if(!best)for(const c of choices)if(!best||c.speech>best.speech)best=c;
    return best;
  }
  // 开会认人用的注册音频由几段拼成，最长 30 秒：声纹按整段算，同一个人换了场合（比如坐得离麦克风远）声音差别很大，
  // 几次会议的都放进去更容易认出。服务端做目标识别只取前 10 秒，所以 chosenAudio 那段放最前，其余按录音从新到旧接上。
  // 已知的人的注册音频：最长 30 秒；最短跟随会议服务的注册门槛（见 meeting-transcriber.js 的 meetingReadySeconds），不写死。
  const ENROLL_MAX=30, enrollMin=()=>meetingReadySeconds.get();
  function enrollmentPlan(p,choices){
    const first=chosenAudio(p,choices);if(!first)return [];
    const plan=[first];let total=first.speech||0;
    for(const c of [...choices].reverse())if(c!==first&&total+(c.speech||0)<=ENROLL_MAX){plan.push(c);total+=c.speech||0;}
    return plan;
  }
  // 注册音频：audio 是放在最前的那段，speech 是拼起来的总长（见 enrollmentPlan）。
  function derive(p,links){
    const b=p.base,said=l=>String(l.from.name||'').trim()&&String(l.from.nameEvidence?.evidence||'').trim();
    const named=[...links].reverse().find(said)||links.find(l=>String(l.from.name||'').trim());
    const plan=enrollmentPlan(p,audioChoices(p,links));
    const last=links[links.length-1];
    const portrait=b.portrait||[...links].reverse().find(l=>l.from.portrait&&l.from.unlike?.id!==p.id)?.from.portrait||null;
    return {...p,portrait,name:b.name||String(named?.from.name||'').trim(),hotwords:[...new Set([...(b.hotwords||[]),...links.flatMap(l=>l.from.hotwords||[])])],
      audio:plan[0]?.audio||null,speech:plan.reduce((s,c)=>s+(c.speech||0),0),nameEvidence:b.name?b.nameEvidence||null:named?.from.nameEvidence||null,
      meetings:joinMeetings(b.meetings||[],links.map(l=>({recordingId:l.recordingId,speaker:l.speaker}))),
      source:last?{recordingId:last.recordingId,recordingName:last.recordingName,speaker:last.speaker}:b.source||null,updated:Date.now()};
  }
  // 重新推导这些人；手动部分为空且已没有任何链接的人（只由某次分人结果建出来的）随之删除，「我」也一并清空。
  async function rebuild(ids){
    const recordings=await records(),people=new Map((await all()).map(p=>[p.id,p]));
    for(const id of new Set(ids)){
      const p=people.get(id);if(!p)continue;const links=linksOf(id,recordings);
      if(emptyBase(p.base)&&!links.length){await remove(id);if(getMe()===id)setMe('');continue;}
      await put(derive(p,links));
    }
    await syncTranscripts();
  }
  // 会议录音的转写文字由片段和当前名字推导：人物改名、改链接或改单句归属后重新生成。
  // 记忆摘要和脑图以转写文字为准，文字变了旧结果自动作废，这里再触发一次整理。
  const transcriptOf=(r,people)=>(r.segments||[]).filter(x=>x&&x.text).map(x=>x.speaker?`${nameIn(r,x,{people})}：${x.text}`:x.text).join('\n');
  async function syncTranscripts(){
    const people=await all();let changed=0;
    await updateRecordings(r=>{if(!r.speakers)return false;const text=transcriptOf(r,people);if(text===r.transcript)return false;r.transcript=text;changed++;return true;});
    if(changed)window.scheduleMemoryRefresh?.();
  }
  // 单句改归属：把第 index 个片段改到本次录音的另一个说话人，或 'new' 新开一个（之后可在「整理说话人」里链到人物）。
  // 注册音频和热词是服务端按整个说话人给的，拆不开；混了两个人的说话人建议同时设为不保存。
  async function moveSegment(recordingId,index,target){
    let label=target,from=null;
    await updateRecordings(r=>{
      const seg=r.id===recordingId&&r.speakers&&r.segments?.[index];if(!seg)return false;
      if(target==='new'){label=String(Math.max(0,...Object.keys(r.speakers).map(Number).filter(Number.isFinite))+1);r.speakers[label]={personId:null,from:{}};}
      if(!r.speakers[label]||seg.speaker===label)return false;
      from=seg.speaker;seg.speaker=label;seg.speakerName=r.speakers[label].from?.name||'';return true;
    });
    await syncTranscripts();render();return from?label:null;
  }
  // 合并一次录音中的两个说话人标签。保留原音，只重写片段归属和这次录音的人物索引。
  async function mergeRecordingSpeakers(recordingId,from,target){
    if(!recordingId||!from||!target||from===target)return false;
    let changed=false;
    await updateRecordings(r=>{
      if(r.id!==recordingId)return false;
      const labels=new Set((r.segments||[]).map(s=>s?.speaker).filter(Boolean));
      if(!labels.has(from)||!labels.has(target))return false;
      for(const segment of r.segments||[])if(segment.speaker===from){segment.speaker=target;segment.speakerName='';changed=true;}
      for(const turn of r.turns||[])if(turn.speaker===from){turn.speaker=target;changed=true;}
      r.speakers={...(r.speakers||{})};
      const source=r.speakers[from],destination=r.speakers[target];
      if(source&&!destination)r.speakers[target]=source;
      delete r.speakers[from];
      if(r.speakerNames?.[from]&&!r.speakerNames?.[target])r.speakerNames[target]=r.speakerNames[from];
      if(r.speakerNames)delete r.speakerNames[from];
      return changed;
    });
    if(changed){await syncTranscripts();render();}
    return changed;
  }
  // 大模型从转写里认出的姓名（见 name-finder.js）写回一条录音：只补还没有名字的说话人——手动改过名、已链到有名字的人物、
  // 或会议服务已认出名字的都不动。名字记在录音的说话人来源上，人物记忆由此重新推导；原音和转写正文不变。
  async function nameRecordingSpeakers(recordingId,found){
    if(!recordingId||!found?.length)return [];
    const people=await all(),applied=new Map();
    const touched=await updateRecordings(r=>{
      if(r.id!==recordingId)return false;
      let changed=false;r.speakers={...(r.speakers||{})};
      for(const p of found){
        const segments=(r.segments||[]).filter(s=>s?.speaker===p.speaker);
        if(!segments.length||r.speakerNames?.[`speaker:${p.speaker}`])continue;
        const link=r.speakers[p.speaker],person=link?.personId?people.find(x=>x.id===link.personId):null;
        if(person?.name||String(link?.from?.name||'').trim()||segments.some(s=>s.speakerName))continue;
        const nameEvidence={evidence:p.evidence,heard:p.heard,basis:p.basis,confidence:p.confidence,source:'client_llm'};
        if(link)r.speakers[p.speaker]={...link,from:{...(link.from||{}),name:p.name,nameEvidence}};
        for(const s of segments)s.speakerName=p.name;
        applied.set(p.speaker,p);changed=true;
      }
      return changed;
    });
    if(applied.size){if(touched.length)await rebuild(touched);else await syncTranscripts();render();}
    return [...applied.values()];
  }
  // 改写录音里的说话人链接：change(recording) 返回是否改动；返回被改动前后涉及的人物 id。
  // 先在读出的副本上找出要改的录音并复制音频（见 fresh），再逐条在一个事务里重读、改、写回，期间别处写入的内容不会被覆盖。
  async function updateRecordings(change){
    const touched=new Set();
    for(const snapshot of await records()){
      if(!change(snapshot))continue;
      const copy=await fresh(snapshot),tx=database.transaction('recordings','readwrite'),store=tx.objectStore('recordings'),r=await request(store.get(snapshot.id));
      if(r){const before=Object.values(r.speakers||{}).map(l=>l?.personId);if(change(r)){before.concat(Object.values(r.speakers||{}).map(l=>l?.personId)).filter(Boolean).forEach(id=>touched.add(id));store.put(reuse(r,copy));}}
      await finish(tx);
    }
    return [...touched];
  }
  // 会议结束后写入：服务端用声纹认出的已知的人链到他，其余新建（疑似的记下待确认）；这次带来的内容记在录音上，人物由此推导。
  async function saveFromMeeting(people,recording){
    if(!people?.length)return 0;
    const existing=new Map((await all()).map(p=>[p.id,p])),now=Date.now(),speakers={};
    for(const p of people){
      const match=p.knownId?existing.get(p.knownId):null,name=match?.name||String(p.name||'').trim();
      // 新人：服务端给出的声纹疑似优先，否则与已有的人同名时提示可能是同一人。
      const sameName=!match&&name?[...existing.values()].find(x=>x.name===name&&!(p.answered||[]).includes(x.id)):null;
      const suspect=match?null:p.suspect?.id&&existing.has(p.suspect.id)?{id:p.suspect.id,similarity:p.suspect.similarity}:sameName?{id:sameName.id,reason:'name'}:null;
      let id=match?.id;
      if(!id){const person={id:crypto.randomUUID(),created:now,updated:now,base:{},suspect};await put(person);existing.set(person.id,person);id=person.id;}
      speakers[p.label||p.speaker]={personId:id,from:{portrait:p.portrait||null,name:String(p.name||'').trim(),nameEvidence:p.nameEvidence||null,hotwords:p.hotwords||[],audio:wav(p.audio),speech:p.speech||0,unlike:p.unlike||null}};
    }
    await updateRecordings(r=>{if(r.id!==recording.id)return false;r.speakers={...(r.speakers||{}),...speakers};return true;});
    await rebuild(Object.values(speakers).map(l=>l.personId));
    render();return people.length;
  }
  // 录音详情里纠正说话人：target 为人物 id、'new'（新建人物）或 null（不保存到人物记忆）。
  async function relink(recordingId,speaker,target){
    let id=target||null;
    if(target==='new'){const now=Date.now();id=crypto.randomUUID();await put({id,created:now,updated:now,base:{},suspect:null});}
    const touched=await updateRecordings(r=>{
      if(r.id!==recordingId)return false;
      r.speakers={...(r.speakers||{})};
      for(const part of r.segments||[])if(part.speaker&&!r.speakers[part.speaker])r.speakers[part.speaker]={personId:null,from:{}};
      const link=r.speakers[speaker];if(!link||link.personId===id)return false;link.personId=id;return true;
    });
    await rebuild(id?[...touched,id]:touched);render();return id;
  }
  // 合并（确认疑似或手动「合并到…」）：此人的所有录音链接改到目标人物，手动部分并入，再推导。之后仍可在录音详情里拆回来。
  // 两人手动部分的注册音频都留着（多出来的放 extra），开会时和他各次录音里的那段一起拼起来用（见 enrollmentPlan）。
  // 名字以目标为准：目标已有名字（手填的或从录音认出的）就不拿被并入的人的手填名字去覆盖。
  async function merge(person,target){
    const a=target.base,b=person.base,theirs=b.audio?{audio:b.audio,speech:b.speech||0,from:`并入的「${label(person)}」`}:null;
    const extra=[...(a.extra||[]),...(theirs?[theirs]:[]),...(b.extra||[])];
    await put({...target,base:{...a,portrait:a.portrait||b.portrait||null,name:a.name||(target.name?'':b.name)||'',hotwords:[...new Set([...(a.hotwords||[]),...(b.hotwords||[])])],audio:a.audio||null,speech:a.audio?a.speech||0:0,extra,pick:a.pick||null,removedRecordings:[...new Set([...(a.removedRecordings||[]),...(b.removedRecordings||[])])],nameEvidence:a.nameEvidence||b.nameEvidence||null,meetings:joinMeetings(a.meetings||[],b.meetings||[]),source:a.source||b.source||null}});
    await updateRecordings(r=>{let changed=false;for(const link of Object.values(r.speakers||{}))if(link?.personId===person.id){link.personId=target.id;changed=true;}return changed;});
    await remove(person.id);if(getMe()===person.id)setMe(target.id,true);
    await rebuild([target.id]);
  }
  // 手动上传的音频转成 16kHz 单声道 wav（注册门槛–30 秒），以便开会时交给服务端比对声纹。
  async function toWav(file){
    const context=new AudioContext();let decoded;try{decoded=await context.decodeAudioData(await file.arrayBuffer());}finally{await context.close();}
    const min=enrollMin();
    if(decoded.duration<min||decoded.duration>ENROLL_MAX)throw new Error(`注册音频需为 ${min}–${ENROLL_MAX} 秒的单人语音。`);
    const offline=new OfflineAudioContext(1,Math.ceil(decoded.duration*16000),16000),source=offline.createBufferSource();source.buffer=decoded;source.connect(offline.destination);source.start();
    const samples=(await offline.startRendering()).getChannelData(0),view=new DataView(new ArrayBuffer(44+samples.length*2)),text=(o,s)=>[...s].forEach((c,i)=>view.setUint8(o+i,c.charCodeAt(0)));
    // 服务端要至少达到注册门槛；听不出这么多说话声就不保存，噪声大、爆音只提示。
    const check=window.audioQuality.review(window.audioQuality.analyze(samples),min);if(check.block)throw Object.assign(new Error(check.block),{shown:true});
    text(0,'RIFF');view.setUint32(4,36+samples.length*2,true);text(8,'WAVE');text(12,'fmt ');view.setUint32(16,16,true);view.setUint16(20,1,true);view.setUint16(22,1,true);view.setUint32(24,16000,true);view.setUint32(28,32000,true);view.setUint16(32,2,true);view.setUint16(34,16,true);text(36,'data');view.setUint32(40,samples.length*2,true);
    samples.forEach((x,i)=>{const v=Math.max(-1,Math.min(1,x));view.setInt16(44+i*2,v<0?v*32768:v*32767,true);});
    return {audio:new Blob([view.buffer],{type:'audio/wav'}),speech:decoded.duration,hint:check.hint||''};
  }

  let editing=null,current=null,personUrls=[],cache=[];
  // 录音详情里某个说话人对应的人物（用于名字胶囊跳转）。
  const personAt=(recordingId,segment,people=cache)=>people.find(p=>meetingsOf(p).some(m=>m.recordingId===recordingId&&owns(p,m,segment)))||null;
  // 片段显示的说话人名字：本次录音里手动改的名字 > 链接人物的当前名字 > 服务端当时给的名字 > 编号。详情、转写文字、记忆、助手都用这一份。
  const nameIn=(recording,segment,{people=cache,fallback}={})=>speakerDisplay(speakerKey(segment.speaker),personAt(recording.id,segment,people)?.name||segment.speakerName||(fallback??formatSpeakerLabel(segment.speaker)),recording.speakerNames||{});
  const node=(tag,cls,text)=>{const e=document.createElement(tag);if(cls)e.className=cls;if(text!=null)e.textContent=text;return e;};
  const status=text=>{el(el('personPage').hidden?'peopleStatus':'personStatus').textContent=text;};
  const time=t=>new Date(t).toLocaleString('zh-CN',{hour12:false});
  // 来源、注册语音时长、更新时间只在详情页显示。
  const details=person=>[person.source?.recordingName&&`来自「${person.source.recordingName}」`,person.speech?`注册语音 ${Number(person.speech).toFixed(1)} 秒`:'',`更新于 ${time(person.updated)}`].filter(Boolean).join(' · ');
  const chips=(box,person)=>{box.replaceChildren();if(person.hotwords?.length)person.hotwords.forEach(w=>box.append(node('span','people-chip',w)));else box.append(node('span','people-muted','暂无热词'));};
  // 全局热词一栏：手填的和来自人物的一起列出，悬停可看来自谁；超过上限的标出本次不发。
  function renderGlobal(people=cache){
    const box=el('peopleGlobalSummary');if(!box)return;const {list,sent,low,dropped}=globalHotwords(people);box.replaceChildren();
    if(!list.length){box.textContent='未设置';return;}
    box.append(node('span','people-global-count',`${sent.length} 个`));
    for(const x of list){
      const chip=node('span','people-chip'+(x.manual?'':' from-person')+(x.sent?'':' dropped'),x.word),s=x.stats;
      chip.title=(x.manual?'手填':`来自 ${x.people.join('、')||'未命名的人'}`)+(s?` · 发过 ${s.sent} 次，出现 ${s.hit} 次`:'')+(x.low?' · 激活率极低，不再发送':!x.sent?` · 超过 ${GLOBAL_LIMIT} 个上限，本次不发`:'');box.append(chip);
    }
    if(low)box.append(node('span','people-muted',`${low} 个激活率极低，已不再发送`));
    if(dropped)box.append(node('span','people-muted',`另有 ${dropped} 个超出上限`));
  }

  function showPortrait(container,person){
    if(!person.portrait)return;
    const image=document.createElement('img');
    image.className='person-portrait';image.alt='';image.src=person.portrait;
    container.prepend(image);
  }
  async function readPortrait(file){
    const url=URL.createObjectURL(file);
    try{
      const image=new Image();image.src=url;await image.decode();
      const edge=Math.min(image.naturalWidth,image.naturalHeight);
      const canvas=document.createElement('canvas');canvas.width=canvas.height=240;
      canvas.getContext('2d').drawImage(image,(image.naturalWidth-edge)/2,(image.naturalHeight-edge)/2,edge,edge,0,0,240,240);
      return canvas.toDataURL('image/jpeg',.88);
    }finally{URL.revokeObjectURL(url);}
  }
  async function render(){
    const list=el('peopleList');if(!list)return;
    let people;try{people=await all();}catch(e){status('人物记忆读取失败。');return;}
    cache=people;renderGlobal(people);
    el('peopleCount').textContent=people.length?`${people.length} 人`:'';
    list.replaceChildren();
    if(!people.length){list.append(node('p','people-empty','还没有人物。使用“多人会议”录音后，注册好的人会自动出现在这里，也可以手动新增。下次开会时会用声纹认出这些人。'));return;}
    for(const person of people){
      const card=node('article','people-card');card.tabIndex=0;card.setAttribute('role','button');card.setAttribute('aria-label',`查看「${label(person)}」`);
      card.onclick=()=>openPerson(person.id);card.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();openPerson(person.id);}};
      const words=person.hotwords||[],box=node('div','people-card-words',words.length?`热词 ${words.length} 个 · ${words.join('、')}`:'暂无热词');box.title=words.join('、');const title=node('strong','',label(person));if(person.id===getMe())title.append(node('span','people-me','我'));showPortrait(title,person);card.append(title,box);
      const target=person.suspect&&people.find(x=>x.id===person.suspect.id);
      if(target)card.append(node('small','people-suspect-note',`可能与「${label(target)}」是同一人，点开确认`));
      list.append(card);
    }
  }
  // 人物详情页：注册音频、热词、各次会议中的逐条发言。
  async function openPerson(id){
    let people;try{people=await all();}catch(e){status('人物记忆读取失败。');return;}
    const person=people.find(p=>p.id===id);if(!person){showPage('history');render();return;}
    current=person.id;el('peopleForm').hidden=true;editing=null;
    el('personName').textContent=label(person);showPortrait(el('personName'),person);if(person.id===getMe())el('personName').append(node('span','people-me','我'));el('personMe').textContent=person.id===getMe()?'取消「我」':'设为我';el('personMeta').textContent=details(person);el('personStatus').textContent='';
    await renderAudios(person);
    chips(el('personHotwords'),person);
    const suspect=el('personSuspect'),target=person.suspect&&people.find(x=>x.id===person.suspect.id);suspect.replaceChildren();suspect.hidden=!target;
    if(target){
      const yes=node('button','secondary','是同一人，合并'),no=node('button','quiet','不是');yes.type=no.type='button';
      suspect.append(node('span','',person.suspect.reason==='name'?`与「${label(target)}」同名，可能是同一人，要合并吗？`:`声纹与「${label(target)}」相似（${Number(person.suspect.similarity||0).toFixed(2)}），可能是同一人。`),yes,no);
      yes.onclick=async()=>{try{await merge(person,target);render();await openPerson(target.id);status(`已并入「${label(target)}」。`);}catch(e){status('合并失败。');}};
      no.onclick=async()=>{try{await put({...person,suspect:null});render();await openPerson(person.id);}catch(e){status('保存失败。');}};
    }
    el('personMergePanel').hidden=true;el('personMerge').hidden=people.length<2;
    await utterances(person);
    showPage('personPage');
  }
  async function changeSample(id,key,removeSample){
    const links=await fresh(linksOf(id,await records())),db=await dbReady;
    const read=await request(db.transaction('people').objectStore('people').get(id));
    if(!read)return;
    const copy=await fresh(read),tx=db.transaction('people','readwrite'),store=tx.objectStore('people');
    const latest=await request(store.get(id));
    if(!latest)return;
    const p=withBase(reuse(latest,copy)),b=p.base;
    if(!audioChoices(p,links).some(c=>c.key===key))return;
    if(!removeSample)b.pick=key;
    else{
      if(b.pick===key)delete b.pick;
      if(key.startsWith('rec:'))b.removedRecordings=[...(b.removedRecordings||[]),key];
      else{
        if(key==='base'){b.audio=null;b.speech=0;}
        else b.extra[Number(key.slice('extra:'.length))]={}; // 保留其余样本的编号和首选设置。
        if(emptyBase(b))b.keepWithoutAudio=true;
      }
    }
    store.put(derive(p,links));await finish(tx);
  }

  async function renderAudios(person){
    const box=el('personAudios'),summary=el('personAudioSummary');
    personUrls.forEach(u=>URL.revokeObjectURL(u));personUrls=[];box.replaceChildren();
    let choices,selection;
    try{
      choices=audioChoices(person,linksOf(person.id,await records()));
      selection=await enrollmentParts(person,choices);
    }catch(e){summary.textContent='声音样本读取失败，请重新打开人物详情。';return;}
    if(current!==person.id)return;
    const {parts,invalid,seconds}=selection,primary=parts.keys().next().value;
    const min=enrollMin();
    summary.textContent=!choices.length?`暂无声音样本。可在「编辑」中添加一段 ${min}–${ENROLL_MAX} 秒的单人语音。`
      :seconds<min?`可用声音不足 ${min} 秒，暂时无法在会议中认出此人。`
      :`会议认人可用 ${parts.size} 段，共 ${Number(seconds.toFixed(1))} 秒（上限 30 秒）。`+
        (choices.length>1?'转写此人的发言时，优先参考首选样本。':'');
    const apply=async(c,removeSample)=>{
      box.inert=true;
      try{
        await changeSample(person.id,c.key,removeSample);
        await render();
        if(current===person.id&&!el('personPage').hidden){
          await openPerson(person.id);
          status(removeSample?'已移除这段声音样本。':'已更新转写首选，下次会议生效。');
        }
      }catch(e){status('声音样本保存失败，请重试。');}finally{box.inert=false;}
    };
    for(const c of choices){
      const row=node('div','person-audio-choice'),heading=node('div','sample-heading'),actions=node('div','sample-actions');
      const duration=`${Number(Number(c.speech).toFixed(1))} 秒`,name=`${c.from} · ${duration}`;
      const player=node('audio');player.controls=true;player.preload='none';player.src=URL.createObjectURL(c.audio);personUrls.push(player.src);
      player.setAttribute('aria-label',`试听：${name}`);
      const active=parts.has(c)&&seconds>=min;
      const state=invalid.has(c)?'未使用 · 音频格式无效':!parts.has(c)?'未使用 · 加入后超过 30 秒'
        :!active?`未使用 · 可用声音不足 ${min} 秒`:c===primary?'用于认人 · 转写首选':'用于认人';
      heading.append(node('strong','',name),node('span',active?'sample-active':'people-muted',state));
      if(choices.length>1&&c!==primary&&!invalid.has(c)){
        const pick=node('button','secondary','设为转写首选');pick.type='button';pick.onclick=()=>apply(c,false);actions.append(pick);
      }
      const del=node('button','quiet danger','移除这段');del.type='button';
      del.onclick=async()=>{
        const message=`${name}。人物资料和原会议录音会保留。`+(choices.length===1?'移除最后一段后，会议将无法凭声音认出此人。':'');
        if(await confirmRecordingAction('移除这段声音样本？',message,'移除这段'))await apply(c,true);
      };
      actions.append(del);row.append(heading,player,actions);box.append(row);
    }
  }
  // 某人在各次录音中的逐条发言，新的在前。早先保存的人只记了最近一次来源，按名字在那次录音里找。
  function speech(person,recordings){
    return meetingsOf(person).map(m=>({m,r:recordings.get(m.recordingId)})).filter(x=>x.r).sort((a,b)=>b.r.created-a.r.created)
      .map(({m,r})=>{const own=(r.segments||[]).filter(s=>s.text&&owns(person,m,s));return {recording:r,segments:own,lines:own.map(s=>s.text)};})
      .filter(g=>g.lines.length);
  }
  async function utterances(person){
    const box=el('personUtterances');box.replaceChildren();
    let recordings=new Map();try{recordings=new Map((await records()).map(r=>[r.id,r]));}catch(e){}
    for(const {recording:r,lines} of speech(person,recordings)){
      // 一次会议一张卡片；点进去打开这次录音，并高亮此人的名字。
      const group=node('div','person-meeting');group.tabIndex=0;group.setAttribute('role','button');group.title='打开这次会议';
      group.onclick=()=>openDetail(r,null,person.id);group.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();group.click();}};
      group.append(node('div','person-meeting-head',`${r.name} · ${time(r.created)}`));lines.forEach(t=>group.append(node('p','person-line',t)));box.append(group);
    }
    if(!box.children.length)box.append(node('p','people-muted','暂无发言记录。'));
  }
  // 助手回答“某人说了什么”时用：问题里提到的人物在所问时间内的发言。
  // 叫人常省掉姓：三字名也认后两字（王小明→小明），四字名也认后两字（欧阳娜娜→娜娜）。
  const aliases=name=>/^[一-鿿]{3,4}$/.test(name)?[name,name.slice(-2)]:[name];
  // 助手回答“某人说了什么”时用：问题里提到的人的发言。所问时间内的排在前面，更早的也带上（可能提到今天的安排），每段都标日期。
  async function recall(question,items){
    const everyone=await all(),pairs=[];
    for(const p of everyone)if(p.name)for(const a of aliases(p.name))pairs.push([a,p.name]);
    pairs.sort((a,b)=>b[0].length-a[0].length);
    // 长的称呼先匹配，匹配过的部分不再参与（张三丰不会带上张三）；同一称呼对应的人都带上。
    const hit=new Set();let rest=question;
    for(const alias of [...new Set(pairs.map(x=>x[0]))])if(rest.includes(alias)){pairs.filter(x=>x[0]===alias).forEach(x=>hit.add(x[1]));rest=rest.split(alias).join('\u0000');}
    const me=everyone.find(p=>p.id===getMe()&&p.name);
    if(me&&/我(?:之前|以前|上次|刚才|昨天|今天|前[两几]天|最近|上周|这周|都)?(?:说|讲|提|聊|答应|承诺|安排|约)/.test(rest))hit.add(me.name);
    const people=everyone.filter(p=>hit.has(p.name)).slice(0,3);
    if(!people.length)return [];
    const ctx=window.memoryContext,now=Date.now(),recordings=new Map(items.map(r=>[r.id,r])),range=ctx.period(question,now),cap=Math.floor(8/people.length),out=[];
    for(const p of people){
      const groups=speech(p,recordings),inRange=g=>g.recording.created>=range.from&&g.recording.created<range.to;
      const ordered=[...groups.filter(inRange),...groups.filter(g=>!inRange(g))],mine=[];
      if(!groups.length)mine.push({source:`人物记忆 · ${p.name}`.slice(0,200),text:`${p.name}在人物记忆中没有发言记录。`});
      else if(range.label&&!groups.some(inRange))mine.push({source:`人物记忆 · ${p.name}`.slice(0,200),text:`${p.name}在${range.label}没有发言记录；下面是更早的发言，可能提到相关安排，请结合日期判断。`});
      // 逐句带时刻和名字；一次录音太长时分成几段，每段都写明是哪天的发言。
      for(const {recording:r,segments} of ordered){
        const said=ctx.lines({...r,segments}).map(l=>({...l,name:''})),stamp=ctx.when(r.created,now);let start=0,part=0;
        while(start<said.length&&mine.length<cap){const piece=ctx.excerpt(r,said.slice(start),now,`${p.name}在${stamp}开始的「${r.name}」中的发言（按顺序）${part?`，续第${part+1}段`:''}`);const used=piece.text.split('\n').length-1;mine.push({...piece,source:`人物记忆 · ${p.name} · ${piece.source}`.slice(0,200)});start+=Math.max(1,used);part++;}
        if(mine.length>=cap)break;
      }
      out.push(...mine.slice(0,cap));
    }
    return out;
  }
  function openForm(person){
    editing=person||null;
    (person?el('personFormSlot'):el('peopleStatus').parentNode).insertBefore(el('peopleForm'),person?null:el('peopleStatus'));
    el('peopleFormTitle').textContent=person?`编辑「${label(person)}」`:'新增人物';
    el('peopleName').value=person?(person.base.name||person.name||''):'';el('peopleHotwords').value=(person?.base.hotwords||[]).join('，');el('peopleAudio').value='';el('peoplePortrait').value='';
    // 来自录音的热词不在这里改：录音里分错人时，到那次录音的详情中纠正说话人即可撤掉。
    const fromMeetings=(person?.hotwords||[]).filter(w=>!(person.base.hotwords||[]).includes(w));el('peopleHotwordsNote').hidden=!fromMeetings.length;el('peopleHotwordsNote').textContent=fromMeetings.length?`另有来自录音的热词：${fromMeetings.join('、')}。如有分错人，请在那次录音的详情中「整理说话人」。`:'';
    el('peopleAudioNote').textContent=person?.audio?'不选择文件则保留现有注册音频。':`可选：${enrollMin()}–${ENROLL_MAX} 秒清晰的单人语音，开会时用于认出这个人。`;
    el('peopleForm').hidden=false;el('peopleName').focus();
  }
  window.addEventListener('DOMContentLoaded',()=>{
    el('peopleGlobalEdit').onclick=()=>{el('peopleGlobalInput').value=getGlobal().join('，');el('peopleGlobalForm').hidden=false;el('peopleGlobalInput').focus();};
    el('peopleGlobalCancel').onclick=()=>{el('peopleGlobalForm').hidden=true;};
    const settingsWords=el('recognitionHotwords'),wordStatus=el('recognitionHotwordsStatus');
    function saveManual(value){
      const list=words(value).map(w=>w.slice(0,30));
      if(list.length>GLOBAL_LIMIT)return '全局热词最多 30 个。';
      try{localStorage.setItem('people-global-hotwords',JSON.stringify(list));}
      catch{return '热词保存失败。';}
      if(settingsWords)settingsWords.value=list.join('，');
      renderGlobal();return '';
    }
    if(settingsWords){
      settingsWords.value=getGlobal().join('，');
      el('recognitionHotwordsForm').onsubmit=event=>{
        event.preventDefault();wordStatus.textContent=saveManual(settingsWords.value)||'已保存，下次识别生效。';
      };
    }
    el('peopleGlobalForm').onsubmit=event=>{
      event.preventDefault();const error=saveManual(el('peopleGlobalInput').value);
      if(error){status(error);return;}el('peopleGlobalForm').hidden=true;status('全局热词已保存，下次开会生效。');
    };
    renderGlobal();
    el('peopleAdd').onclick=()=>openForm(null);
    el('peopleCancel').onclick=()=>{el('peopleForm').hidden=true;editing=null;};
    el('personBack').onclick=()=>{el('peopleForm').hidden=true;editing=null;showPage('history');};
    el('personMe').onclick=async()=>{const person=(await all()).find(p=>p.id===current);if(!person)return;if(!person.name){el('personStatus').textContent='请先编辑填写名字，再设为「我」。';return;}const was=getMe()===person.id;setMe(was?'':person.id);render();await openPerson(person.id);el('personStatus').textContent=was?'已取消。':`已设为「我」：助手会把「${person.name}」当作你。`;};
    // 手动合并：同一个人被存成了几个人物时，把这个人并入另一个人（录音链接、热词、手填内容都并过去，这个人物删除）。之后仍可在录音详情的「整理说话人」里改回。
    el('personMerge').onclick=async()=>{
      const people=await all(),person=people.find(p=>p.id===current),others=people.filter(p=>p.id!==current),box=el('personMergePanel');if(!person||!others.length)return;
      // 没名字的人都叫「未命名说话人」，带上来源和注册语音时长才分得清。
      const pick=node('select');pick.setAttribute('aria-label','并入哪个人');pick.append(...others.map(p=>new Option([label(p),p.source?.recordingName&&`来自「${p.source.recordingName}」`,p.speech&&`注册语音 ${Number(p.speech).toFixed(1)} 秒`].filter(Boolean).join(' · '),p.id)));
      const ok=node('button','secondary','合并'),cancel=node('button','quiet','取消');ok.type=cancel.type='button';
      box.replaceChildren(node('span','',`把「${label(person)}」并入：`),pick,ok,cancel,node('small','','他的录音、热词都会并过去，这个人物随之删除；两人的注册音频都留着，开会时拼在一起用（最长 30 秒）。之后可在录音详情的「整理说话人」里改回。'));
      box.hidden=false;pick.focus();cancel.onclick=()=>{box.hidden=true;el('personMerge').focus();};
      ok.onclick=async()=>{const target=others.find(p=>p.id===pick.value);if(!target)return;ok.disabled=true;try{await merge(person,target);render();await openPerson(target.id);status(`已把「${label(person)}」并入「${label(target)}」。`);}catch(e){ok.disabled=false;status('合并失败。');}};
    };
    el('personEdit').onclick=async()=>{const person=(await all()).find(p=>p.id===current);if(person)openForm(person);};
    el('personDelete').onclick=async()=>{const person=(await all()).find(p=>p.id===current);if(!person||!confirm(`确定删除「${label(person)}」？注册音频也会一并删除。`))return;try{await updateRecordings(r=>{let changed=false;for(const link of Object.values(r.speakers||{}))if(link?.personId===person.id){link.personId=null;changed=true;}return changed;});await remove(person.id);if(getMe()===person.id)setMe('');await syncTranscripts();showPage('history');status('已删除。');render();}catch(e){status('删除失败。');}};
    el('peopleForm').onsubmit=async event=>{
      event.preventDefault();
      const name=el('peopleName').value.trim(),file=el('peopleAudio').files[0];
      if(!name&&!editing?.audio&&!file){status('请填写名字或选择注册音频。');return;}
      const now=Date.now(),person={...(editing||{id:crypto.randomUUID(),created:now,suspect:null,base:{}}),updated:now};person.base={...person.base,name,hotwords:words(el('peopleHotwords').value)};
      let hint='';
      try{const photo=el('peoplePortrait').files[0];if(photo)person.base.portrait=await readPortrait(photo);if(file){const {hint:note,...wav}=await toWav(file);Object.assign(person.base,wav);hint=note;}await put(person);await rebuild([person.id]);el('peopleForm').hidden=true;const wasEditing=editing;editing=null;render();if(wasEditing)await openPerson(person.id);status(hint?`已保存。${hint}`:'已保存。');}catch(e){status(e.shown||e.message?.includes('秒')?e.message:'保存失败。');}
    };
    render();
  });
  window.peopleMemory={nameOf:id=>cache.find(p=>p.id===id)?.name||'',all,knownSpeakers,meetingHotwords,noteHotwords,saveFromMeeting,relink,rebuild,moveSegment,mergeRecordingSpeakers,nameRecordingSpeakers,nameIn,render,recall,personAt,open:openPerson,me:async()=>{const id=getMe();return id?(await all()).find(p=>p.id===id)||null:null;}};
})();
