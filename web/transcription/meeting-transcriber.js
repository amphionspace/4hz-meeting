'use strict';
// 多人会议：通过本机后端 /api/speaker-stream 中转到 speaker-enroll 服务，自动注册并按人转写。
// 注册门槛：攒够多少秒干净语音算注册好、开始按人转写，也是开会前交给服务端的已知的人注册音频的最短长度。
// 一律以服务端每次会话 ready 里的 reference_ready_seconds 为准，记在本机，供下次开会前筛人、人物记忆里的提示用，
// 服务端调整门槛时客户端不用改。服务端把自己生成的注册音频当已知的人的音频收（会后 profiles 可直接交回），
// 所以已知的人的最短长度不会超过这个值。从没连上过会议服务时按 2 秒（服务端 2026-11-24 起的值）。
const meetingReadySeconds={
  get(){try{const v=Number(localStorage.getItem('fourhz-meeting-ready-seconds'));if(v>0)return v;}catch(e){}return 2;},
  set(v){v=Number(v);if(v>0)try{localStorage.setItem('fourhz-meeting-ready-seconds',String(v));}catch(e){}},
};
class MeetingTranscriber extends Transcriber {
  constructor(onText,onStatus,speakerLimit){super(onText,onStatus);this.speakerLimit=speakerLimit;this.readySeconds=meetingReadySeconds.get();this.rows=new Map();this.primaryRows=new Map();this.turnList=[];this.roster=[];this.enrollments=new Map();this.memories={};this.profiles=null;this.knownNames=new Map();this.answered=new Set();this.answerLog=[];this.thresholds=null;this.ordinals=new Map();this.notKnown=new Set();this.chain=Promise.resolve();this.pending=0;this.ok=true;this.active=false;this.polling=Promise.resolve();this.turnNotes=new Map();this.hinted=new Set();this.llmNames=new Map();this.nameSeen=new Set();this.nameFails=0;
    // 会议服务开了不分人的普通识别（ready.plain_transcript）：plainRows 是每段的原文（plain:段号），plainFailed 是普通识别失败、退回 MOSS 文字的段。
    this.plain=false;this.plainRows=new Map();this.plainFailed=new Set();
    // 全天录音：会话断了自动重开（见 docs/all-day-recording.md）。epoch 是第几个会话，offset 是它的第一块音频在整场录音里的秒数；
    // pastRoster / pastPeople 是之前会话里的人，alias 把新会话里被认作「本场之前某人」的编号映射回原编号。
    this.epoch=0;this.offset=0;this.offsetFor=null;this.pastRoster=[];this.pastPeople=new Map();this.alias=new Map();
    this.outbox=[];this.outboxBytes=0;this.lagging=false;this.audioSeconds=0;this.samples=0;this.connected=false;this.stopping=false;this.retry=0;this.gaps=0;this.lostSeconds=0;}
  // 每个请求都带明确的会话：重连后旧会话迟到的请求不会落到新会话上。timeout 防止网络卡住时请求永远不返回。
  async request(action,extra={},{session=this.session,timeout=0}={}){
    const controller=timeout&&typeof AbortController!=='undefined'?new AbortController():null,timer=controller?setTimeout(()=>controller.abort(),timeout):null;
    let response;
    try{response=await fetch('/api/speaker-stream',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({action,session,...extra}),signal:controller?.signal});}
    catch(e){throw new Error(action==='start'?'无法开始多人会议转写，请检查网络和服务配置。':'多人会议服务请求失败，请检查网络和服务配置；原音频仍会保存。');}
    finally{if(timer)clearTimeout(timer);}
    if (!response.ok) {
      const error = new Error(action === 'start'
        ? '无法开始多人会议转写，请检查网络和服务配置。'
        : '多人会议服务请求失败，请检查网络和服务配置；原音频仍会保存。');
      if (action === 'chunk' && response.status === 429) error.code='audio_backpressure';
      if (action === 'start' && response.status === 503) {
        error.message = '多人会议尚未配置。也可以关闭实时转写，仅录制原音。';
        error.code = 'meeting_key_missing';
      }
      throw error;
    }
    return response.json();
  }
  // 已知的人在人物记忆里现在的名字：会上改了名这里立刻跟着变（服务端只知道开会时发过去的名字）。
  knownName(id){return window.peopleMemory?.nameOf?.(id)||this.knownNames.get(id)||'';}
  // 显示名：本场会议里本人说出的名字（服务端带原话依据的 memory，如「改名了，我叫张三」）优先，其次大模型补认的，
  // 再次是声纹认出的已知人物在本机的名字；只来自已知资料的名字（依据为空）不算本场说出的。
  // 一场会议里不出现两个同名的人：大模型、服务端认出的名字和更早的人重名时，后来的人不用这个名字（显示他的默认名），
  // 免得名单和正文里出现两个「远神」。
  name(id){
    const named=this.autoName(id);if(!named)return '';
    const people=[...this.pastRoster,...this.roster].filter((s,i,all)=>all.findIndex(o=>o.id===s.id)===i&&!this.mergedAway?.has(s.id));
    people.sort((a,b)=>Number(this.short(a.id))-Number(this.short(b.id)));
    // 也不能和别人的默认名（青竹、远山…）重名：会上大家常提到「远山」，被认成某人的名字后就会出现两个远山。
    const isDefault=other=>other.id!==id&&!this.autoName(other.id)&&window.formatSpeakerLabel?.(this.short(other.id))===named;
    if(people.some(isDefault))return '';
    return people.find(s=>this.autoName(s.id)===named)?.id===id?named:'';
  }
  // 名字一旦显示出来就不再自动改：会上听到的名字（如有人开玩笑说「我是那个远神」）只作为建议，在说话人卡片上点「采用」才换，
  // 免得同事从「远山」突然变成「远神」。按声音认出的已知人物不受限（那是认人，不是听名字）。
  autoName(id){
    const heard=this.heardName(id),s=this.roster.find(s=>s.id===id)||this.pastRoster.find(s=>s.id===id);
    if(s?.known?.id&&window.peopleMemory?.nameOf?.(s.known.id))return heard;
    this.shownNames??=new Map();this.autoNamed??=new Set();this.declinedNames??=new Set();
    if(!this.shownNames.has(id))this.shownNames.set(id,heard);
    // 「听到名字自动改名」（默认开）：还在用默认名（青竹、晚风…）的人，会上听到他的名字就直接换上；
    // 已经换过、或操作人员点过「撤销」的不再自动改，免得名字来回变。和别人重名的不在这里换（name() 会拦下，仍作为建议）。
    if(heard&&!this.shownNames.get(id)&&!this.declinedNames.has(id)&&window.autoApplyHeardName?.()!==false){
      this.shownNames.set(id,heard);this.autoNamed.add(id);
    }
    return this.shownNames.get(id);
  }
  // 卡片上「撤销」自动改名：回到默认名，这一场不再自动改他的名字（仍会提示听到的名字，可手动「采用」）。
  undoAutoName(id){
    const full=this.idOf?.(id)||id;
    this.shownNames?.set(full,'');this.autoNamed?.delete(full);(this.declinedNames??=new Set()).add(full);
  }
  autoNamedName(id){return this.autoNamed?.has(id)?this.shownNames.get(id)||'':'';}
  // 会上听到、但没自动换上的名字：卡片上作为建议显示。
  suggestedName(id){const heard=this.heardName(id);return heard&&heard!==this.autoName(id)?heard:'';}
  heardName(id){
    const s=this.roster.find(s=>s.id===id)||this.pastRoster.find(s=>s.id===id);if(!s)return '';
    const memory=this.memories[id],said=memory?.name&&memory.name_evidence?.evidence?memory.name:'';
    if(said)return said;
    const guessed=this.llmNames.get(id)?.name||'';
    if(this.notKnown.has(id))return guessed||(memory?.name_evidence?.evidence===''?'':memory?.name||s.name||'');
    if(s.known?.id){const mine=window.peopleMemory?.nameOf?.(s.known.id);if(mine)return guessed||mine;}
    return memory?.name||s.name||guessed||'';
  }
  // 服务端编号形如 spk_<毫秒>_<UUID>，界面上按出现顺序显示为 1、2、3…
  short(id){if(!id)return '';if(!this.ordinals.has(id))this.ordinals.set(id,String(this.ordinals.size+1));return this.ordinals.get(id);}
  // id 用这一行自己的键（说话人:段号 等），别的行插入或删除时不变；按行号编 id 会让下面的行整片错位、重新逐字显示。
  // 按人转写带的是整段的起止时间：同一段里几个人说话时时间完全一样，先后会乱（后说的人排到前面、一个人的话被别人隔开）。
  // 用这段里服务端给的轮次（谁在几秒说话）取这个人真正开口的时间；轮次到达时还没注册的人那几轮是无主的，取这段里第一轮无主的时间。
  spokeAt(row){
    if(!row.speaker||!Number.isFinite(row.start)||!Number.isFinite(row.end))return row.start;
    const inside=this.turnList.filter(t=>t.start>=row.start-.05&&t.start<row.end+.05);
    const own=inside.filter(t=>t.speaker===row.speaker),free=inside.filter(t=>!t.speaker||!this.roster.some(s=>s.id===t.speaker&&s.enrolled));
    const pick=own.length?own:free;
    return pick.length?Math.min(...pick.map(t=>t.start)):row.start;
  }
  // 移除的人：移除之后说的话不显示、不保存（移除前的保留）；加回后全部恢复（行一直留着，只是不出）。
  // 彻底移除的人：到彻底移除为止说的话都不显示、不保存；之后他再开口，按新出现的人加回来（只显示之后的话）。
  // 显示、保存都经过这里；判断原文是否已被分人结果覆盖时仍算上这些行，免得他的话又以「未确认说话人」出现。
  hiddenRow(key,speaker){
    const id=this.canon(speaker||'');
    if(!id)return false;
    if(this.purgedRows?.get(id)?.has(key))return true;
    const info=this.removedInfo?.get(id);
    return !!info&&!info.kept.has(key);
  }
  formatSegments(rows, speakerOf, live=false){
    return rows.filter(([id,row])=>row.text&&!this.hiddenRow(id,speakerOf(row))).map(([id,row])=>[id,row,row.raw?row.start:this.spokeAt(row)])
      .sort(([,a,x],[,b,y])=>(x||0)-(y||0) || (a.start||0)-(b.start||0) || String(a.segment).localeCompare(String(b.segment),undefined,{numeric:true}))
      .map(([id,row,at])=>{
        const timed=Number.isFinite(at)&&at>=0&&at<=86400;
        const speaker=speakerOf(row);
        return {id,text:row.text,final:!row.partial,speaker:this.short(speaker),speakerName:this.name(speaker),...(row.raw?{raw:true}:{}),
          ...(live && !speaker ? {candidate:this.short(row.speaker_candidate),ambient:true} : {}),
          ...(timed?{at,rangeStart:at,approximate:false}:{approximate:true}),
          ...(timed&&Number.isFinite(row.end)&&row.end>row.start&&row.end<=86400?{rangeEnd:row.end}:{})};
      });
  }
  primarySegments(){
    const rows=[...this.primaryRows];
    const live=new Set(rows.filter(([,row])=>row.live).map(([,row])=>row.segment));
    return rows.filter(([,row])=>row.live||!live.has(row.segment));
  }
  registeredSpeakers(){
    return new Set([...this.enrollments.keys(),...this.roster.filter(person=>person.enrolled).map(person=>person.id)]);
  }
  segments(live=false){
    if(this.plain)return this.plainSegments(live);
    const primary=this.primarySegments();
    const covered=new Set(primary.map(([,row])=>row.segment));
    const fallback=[...this.rows].filter(([,row])=>!covered.has(row.segment));
    const registered=this.registeredSpeakers();
    return this.formatSegments([...primary,...fallback],row=>row.speaker||
      (registered.has(row.speaker_candidate)?row.speaker_candidate:''),live);
  }
  // 中文会议里 MOSS 常把短促的声音和噪声写成英文，开了普通识别时它的文字不再显示（音轨仍按它画）：
  // 已注册的人各自的按人转写；普通识别失败的段照旧用 MOSS 的。录音时（live）每段前面另有一行普通识别的原文（未分人，
  // 包含所有人的话），只显示、不保存：会议纪要、人物记忆、姓名识别只看分人的结果。
  // a 里的字有多少出现在 b 里（按相邻两字计，忽略标点空格），0~1。用来判断两段识别是不是同一批话。
  static coverage(a,b){
    const clean=s=>String(s||'').replace(/[\s\p{P}]/gu,''),x=clean(a),y=clean(b);if(x.length<2)return y.includes(x)?1:0;
    const pool=new Map();for(let i=0;i<y.length-1;i++){const k=y.slice(i,i+2);pool.set(k,(pool.get(k)||0)+1);}
    let hit=0;for(let i=0;i<x.length-1;i++){const k=x.slice(i,i+2),n=pool.get(k);if(n){hit++;pool.set(k,n-1);}}
    return hit/(x.length-1);
  }
  plainSegments(live){
    const failed=this.primarySegments().filter(([,row])=>this.plainFailed.has(row.segment));
    const own=[...this.rows].filter(([,row])=>row.speaker&&!row.preliminary&&!this.plainFailed.has(row.segment));
    const registered=this.registeredSpeakers();
    // 原文和分人的结果说的是同一批话：原文按句拆开，已被分人结果覆盖的句子不再显示，免得同一句话在正文和「未确认说话人」里各出现一次；
    // 只留下没人认领的句子（多是还没认出的人说的）。两种识别的分段边界会错开几个字，比对时连同前后相邻段的分人结果一起看。
    const ownText=new Map(),order=segment=>Number(String(segment).match(/(\d+)$/)?.[1]);
    for(const [,row] of own)if(!row.partial)ownText.set(row.segment,(ownText.get(row.segment)||'')+row.text);
    const nearby=segment=>{const n=order(segment);if(!Number.isFinite(n))return ownText.get(segment)||'';
      return [...ownText].filter(([key])=>Math.abs(order(key)-n)<=1).map(([,text])=>text).join('');};
    const unclaimed=row=>{
      if(this.solution || !ownText.has(row.segment))return row;
      const around=nearby(row.segment),left=(String(row.text).match(/[^。！？!?；;]+[。！？!?；;]*/g)||[]).filter(sentence=>MeetingTranscriber.coverage(sentence,around)<.5).join('').trim();
      return left?{...row,text:left}:null;
    };
    // 保存时：已被分人结果覆盖的句子不存（同一句话不存两种写法）；其余原文都存——有人一直没注册上时，这是他的话唯一的记录。
    // 录音时没人认领的原文：这段时间里主要是谁在说（服务端分段给的发言起止，占六成以上），就先挂在他名下「待确认」，
    // 和右侧名单、发言时间轴对得上（注册好之前服务端只告诉是谁在说，不给他说了什么）；只是显示，不按他保存。
    const likely=row=>{
      if(!Number.isFinite(row.start)||!Number.isFinite(row.end)||row.end<=row.start)return '';
      const time=new Map();let total=0;
      for(const turn of this.turnList){
        const overlap=Math.min(turn.end,row.end)-Math.max(turn.start,row.start);
        if(overlap<=0||!turn.speaker)continue;
        const id=this.canon(turn.speaker);total+=overlap;time.set(id,(time.get(id)||0)+overlap);
      }
      const [id,spoke]=[...time].sort((a,b)=>b[1]-a[1])[0]||[];
      // 已注册的人有自己的按人转写；他名下没认领的原文多半是别人的，不往他身上挂。
      return id&&spoke>=total*.6&&!registered.has(id)&&!this.removedSpeakers?.has(id)&&!this.dormant?.has(id)?id:'';
    };
    const plain=live?[...this.plainRows].map(([id,row])=>{const left=unclaimed(row);return [id,left&&{...left,speaker_candidate:likely(left)||left.speaker_candidate}];}).filter(([,row])=>row)
      // 保存时同样一个字不丢：整段没人认领的原文、有人认领的段里剩下的句子、没等到定稿的原文都存下来（记在「未确认说话人」名下）
      :[...this.plainRows].map(([id,row])=>{const left=unclaimed(row);return [id,left&&{...left,partial:false,raw:false}];}).filter(([,row])=>row);
    return this.formatSegments([...plain,...own,...failed],row=>row.speaker||
      (registered.has(row.speaker_candidate)?row.speaker_candidate:''),live);
  }
  captionSegments(live=false){
    const assigned=[...this.rows].filter(([,row])=>row.speaker&&row.text?.trim());
    const covered=new Set(assigned.map(([,row])=>`${row.segment}:${row.speaker}`));
    const assignedSegments=new Set(assigned.map(([,row])=>row.segment));
    const registered=this.registeredSpeakers();
    const speakerOf=row=>row.speaker||(registered.has(row.speaker_candidate)?row.speaker_candidate:'');
    const fallback=this.primarySegments().filter(([,row])=>{
      const speaker=speakerOf(row);
      if(!speaker && live)return row.speaker_candidate ? !covered.has(`${row.segment}:${row.speaker_candidate}`) : !assignedSegments.has(row.segment);
      return speaker&&!covered.has(`${row.segment}:${speaker}`);
    });
    return this.formatSegments([...assigned,...fallback],speakerOf,live);
  }
  updatePrimary(event){
    if(event.type==='partial'&&typeof event.text==='string'&&event.text.trim()){
      const previous=[...this.primaryRows.values()].filter(row=>row.segment===event.segment&&!row.live);
      const normalize=text=>text.replace(/[^\p{L}\p{N}]/gu,'');
      const settled=normalize(previous.map(row=>row.text).join(''));
      const key=`live:${event.segment}`, incoming=normalize(event.text);
      const previousLive=this.primaryRows.get(key);
      if(settled&&settled.startsWith(incoming))return;
      if(previousLive&&normalize(previousLive.text).startsWith(incoming)&&
          normalize(previousLive.text).length>incoming.length)return;
      const start=event.start??previousLive?.start??previous.find(row=>Number.isFinite(row.start))?.start;
      this.primaryRows.set(key,{segment:event.segment,text:event.text,partial:true,live:true,speaker:'',
        start:Number.isFinite(start)?start:Number.MAX_SAFE_INTEGER});
    }else if(event.type==='segment'&&Array.isArray(event.turns)){
      const turns=event.turns.filter(turn=>typeof turn?.text==='string'&&turn.text.trim());
      if(!turns.length)return;
      for(const [id,row] of this.primaryRows)if(row.segment===event.segment)this.primaryRows.delete(id);
      turns.forEach((turn,index)=>this.primaryRows.set(`segment:${event.segment}:${index}`,
        {...turn,segment:event.segment,partial:false}));
    }else if(event.type==='speaker_merge'&&event.from_speaker&&event.into_speaker){
      for(const row of this.primaryRows.values()){
        if(row.speaker===event.from_speaker)row.speaker=event.into_speaker;
        if(row.speaker_candidate===event.from_speaker)row.speaker_candidate=event.into_speaker;
      }
    }
  }
  // 多音轨视图用：MOSS 每段给出的逐人起止时间（秒）；只保留有文字的人。
  laneTurns(){const shown=new Set(this.captionSegments().map(s=>s.speaker));return this.turnList.map(t=>({speaker:this.short(t.speaker),start:t.start,end:t.end})).filter(t=>shown.has(t.speaker));}
  text(){return this.segments().map(s=>s.speaker?`${s.speakerName||formatSpeakerLabel(s.speaker)}：${s.text}`:s.text).join('\n');}
  // 服务端说明了每句话为什么没能用来攒注册音频（segment.turns[].note）。还没注册好的人最近 6 句里有 4 句是同一原因时，提醒一次怎么办。
  // 只看认得出是谁的话：认不出是谁的多是远处别人的声音或噪声。用服务端日志里 149 场会议模拟这个规则，太吵约 2 场、太短约 15 场会提醒。
  // 例外：一个人都还没认出来时句子全都没署名，上面的规则永远不提醒，看起来就是「一直不分人」（车里、嘈杂现场）。
  // 这时只看「太吵」：最近 6 句没署名的话里有 4 句太吵就提醒一次。按服务端日志 684 场会议模拟，约 26 场会提醒，其中 17 场整场都没认出人。
  noteHints(turns){
    const why={noisy:['说话声音太小或背景太吵','请 TA 靠近麦克风，或换到安静的地方'],overlap:['常和别人同时说话','请大家轮流发言'],short:['每次只说一两个字','可以请 TA 多说几句，比如做个自我介绍']};
    for(const turn of turns){
      const s=this.roster.find(s=>s.id===(turn.speaker||turn.speaker_candidate));
      if(!s&&!this.roster.some(p=>p.enrolled)){
        const recent=[...(this.turnNotes.get('')||[]),turn.note??null].slice(-6);this.turnNotes.set('',recent);
        if(recent.filter(n=>n==='noisy').length<4||this.hinted.has(':noisy')||!this.active||!this.ok)continue;
        this.hinted.add(':noisy');
        this.onStatus('说话声音太小或背景太吵，还认不出是谁在说话：请靠近麦克风，或换到安静的地方。');
        continue;
      }
      if(!s||s.enrolled)continue;
      const recent=[...(this.turnNotes.get(s.id)||[]),turn.note??null].slice(-6);this.turnNotes.set(s.id,recent);
      const reason=Object.keys(why).find(r=>recent.filter(n=>n===r).length>=4);
      if(!reason||this.hinted.has(`${s.id}:${reason}`)||!this.active||!this.ok)continue;
      this.hinted.add(`${s.id}:${reason}`);
      this.onStatus(`「${this.name(s.id)||formatSpeakerLabel(this.short(s.id))}」${why[reason][0]}，还攒不够 TA 的注册音频：${why[reason][1]}。`);
    }
  }
  // 之前会话里的人的编号（本场内唯一）。
  isPast(id){return !!id&&this.pastRoster.some(s=>s.id===id);}
  canon(id){return this.alias.get(id)||id;}
  // 把服务端事件换算到整场录音：编号映射回本场原编号，时间加上本会话的偏移，段号加上会话序号（各会话的段号都从头数）。
  adopt(raw){
    if(raw.type==='speakers'){
      for(const s of raw.speakers||[])if(s?.known?.id&&this.isPast(s.known.id)&&!this.alias.has(s.id)){this.alias.set(s.id,s.known.id);this.absorb(s.id,s.known.id);}
      return raw;
    }
    if(!this.epoch&&!this.alias.size)return raw;
    const e={...raw},t=v=>Number.isFinite(v)?v+this.offset:v;
    for(const k of ['speaker','from_speaker','into_speaker'])if(typeof e[k]==='string')e[k]=this.canon(e[k]);
    if(this.epoch&&e.segment!=null)e.segment=`${this.epoch}:${e.segment}`;
    if(this.epoch){e.start=t(e.start);e.end=t(e.end);}
    if(Array.isArray(e.turns))e.turns=e.turns.map(x=>({...x,speaker:typeof x.speaker==='string'?this.canon(x.speaker):x.speaker,start:this.epoch?t(x.start):x.start,end:this.epoch?t(x.end):x.end}));
    return e;
  }
  // from 的话、发言轨迹和资料并到 to 名下（服务端合并说话人，或新会话认出是本场之前的人）。
  absorb(from,to){
    if(!from||!to||from===to)return;
    for(const t of this.turnList)if(t.speaker===from)t.speaker=to;
    const merged=new Map();
    for(const row of this.rows.values()){
      if(row.speaker===from)row.speaker=to;
      const key=`${row.speaker}:${row.segment}`;const prior=merged.get(key);
      if(!prior||(!row.partial&&prior.partial)||(row.text||'').length>(prior.text||'').length)merged.set(key,row);
    }
    this.rows=merged;
    if(this.enrollments.has(from)){this.enrollments.set(to,this.enrollments.get(from));this.enrollments.delete(from);}
    if(this.memories[from]){this.memories[to]=this.memories[from];delete this.memories[from];}
    if(this.llmNames.has(from)&&!this.llmNames.has(to))this.llmNames.set(to,this.llmNames.get(from));this.llmNames.delete(from);
    // 只有新会话里临时编的号可以收回；之前会话的人都有过显示编号，留着。
    if(this.alias.get(from)===to&&this.ordinals.has(from)&&this.ordinals.get(from)===String(this.ordinals.size))this.ordinals.delete(from);
  }
  receive(raw){
    const event=this.adopt(raw);
    const key=`${event.speaker}:${event.segment}`;
    if(Number.isFinite(event.segment))this.latestSegment=Math.max(this.latestSegment??-1,event.segment);
    this.updatePrimary(event);
    if(event.type==='speakers'){
      const removed=new Set(this.roster.filter(s=>!event.speakers.some(n=>n.id===s.id)).map(s=>s.id));
      // 手动移除的人（removeSpeaker）服务端仍会列出：本场不再显示、不进人物记忆。
      this.serverRoster=event.speakers;
      for(const s of event.speakers)if(this.removedInfo?.has(s.id))this.removedInfo.get(s.id).person=s;
      this.roster=event.speakers.filter(s=>!this.removedSpeakers?.has(s.id)&&!this.dormant?.has(s.id)&&!this.mergedAway?.has(s.id));
      for(const [id,row] of this.rows)if(removed.has(row.speaker))this.rows.delete(id);
      for(const id of removed){this.enrollments.delete(id);delete this.memories[id];}
      this.renderSuspects();
      this.onSpeakers?.();
    }else if(event.type==='enrollment'){if(event.audio)this.enrollments.set(event.speaker,event);this.onSpeakers?.();return;
    }else if(event.type==='memory'){
      this.memories[event.speaker]=event.memory||{};
      this.updateHints();this.onText(this.text(),this.segments(true));return;
    }else if(event.type==='profiles'){this.profiles=Array.isArray(event.profiles)?event.profiles:null;return;
    }else if(event.type==='speaker_limit'){
      // 人数满了（设置里的「说话人人数上限」）：之后只保留这几位的内容，清掉之前留下的其他人和无署名的文字。
      const kept=new Set([...(event.admitted||[]).map(id=>this.canon(id)),...this.pastRoster.map(s=>s.id)]);
      const keep=row=>kept.has(this.canon(row.speaker||row.speaker_candidate||''));
      for(const [id,row] of this.primaryRows)if(!keep(row))this.primaryRows.delete(id);
      for(const [id,row] of this.rows)if(!row.speaker?row.partial:!keep(row))this.rows.delete(id);
      this.plainRows.clear();
      this.turnList=this.turnList.filter(keep);
      if(!this.limitAnnounced){this.limitAnnounced=true;this.onStatus(`本场只记录前 ${event.limit} 位说话人，其他人的发言不显示、不保存。`);}
      this.onText(this.text(),this.segments());return;
    }else if(event.type==='ready'){this.plain=event.plain_transcript===true;
      this.solution = event.solution === true;
      // 注册门槛以这次会话服务端给的为准（见文件开头 meetingReadySeconds）；旧版服务端不给时沿用上次的。
      if(Number(event.reference_ready_seconds)>0){this.readySeconds=Number(event.reference_ready_seconds);meetingReadySeconds.set(this.readySeconds);}return;
    }else if(event.type==='plain_transcript'||event.type==='plain_transcript_partial'){
      // 每段一行，后到的替换先到的；整段的最终结果到了以后，迟到的中间结果不再顶掉它。文字为空表示这段没听到人说话。
      const key=`plain:${event.segment}`,partial=event.type==='plain_transcript_partial';
      if(partial&&this.plainRows.get(key)?.partial===false)return;
      if(!event.text?.trim())this.plainRows.delete(key);
      else this.plainRows.set(key,{segment:event.segment,start:event.start,end:event.end,text:event.text,partial,speaker:'',raw:true});
    }else if(event.type==='plain_transcript_failure'){this.plainFailed.add(event.segment);this.plainRows.delete(`plain:${event.segment}`);
    }else if(event.type==='llm'){return;
    }else if(event.type==='llm_error'){
      // 每失败一轮服务就发一次；同样的原因只提示一次。转写不受影响，下一轮会自动重试。
      const reason={http_status:`接口返回 ${event.status||'错误'}`,timeout:'请求超时',connection:'连接不上',bad_response:'返回格式不对'}[event.reason]||'请求失败';
      if(this.llmError!==reason){this.llmError=reason;this.onStatus(`识别姓名用的大模型${reason}，请检查「服务与密钥 → 大模型」的地址、模型和密钥；转写不受影响。`);}return;
    }else if(event.type==='hotwords'){if(event.accepted?.length)this.onStatus(`已带入 ${event.accepted.length} 个全局热词。`);return;
    }else if(event.type==='known_speakers'){this.thresholds=event.thresholds||null;this.knownLoadingUntil=0;if(event.accepted?.length)this.onStatus(`已带入 ${event.accepted.length} 位已知的人，认出后直接按其身份转写。`);return;
    }else if(event.type==='partial'){
      // 注册前没有按人的实时结果，用 MOSS 的中间结果先出字；该段的 segment 或按人转写到达后替换。
      // 这一段已有按人的文字时不再显示 MOSS 的：两种中间结果约每 0.3 秒交替到达，否则那一行会一直出现又消失。
      const owned=[...this.rows.values()].some(row=>row.segment===event.segment&&row.speaker&&row.text&&!row.preliminary);
      if(!event.text)this.rows.delete(`live:${event.segment}`);else if(!owned)this.rows.set(`live:${event.segment}`,{segment:event.segment,start:Number.MAX_SAFE_INTEGER,text:event.text,partial:true,speaker:''});
    }else if(event.type==='speaker_merge'){
      const from=event.from_speaker,to=event.into_speaker;
      if(typeof from!=='string'||typeof to!=='string'||!from||!to)return;
      this.absorb(from,to);this.updateHints();this.onText(this.text(),this.segments(true));return;
    }else if(event.type==='segment'){
      this.noteHints(event.turns||[]);
      for(const turn of event.turns||[])if(turn.speaker&&Number.isFinite(turn.start)&&Number.isFinite(turn.end))this.turnList.push({speaker:turn.speaker,start:turn.start,end:turn.end});
      this.rows.delete(`live:${event.segment}`);
      (event.turns||[]).forEach((turn,i)=>{if(!this.rows.has(`${turn.speaker}:${event.segment}`))this.rows.set(`pre:${event.segment}:${i}`,{...turn,segment:event.segment,partial:true,preliminary:true});});
    }else if(event.type==='transcript'||event.type==='transcript_partial'){
      if(event.type==='transcript_partial'&&this.rows.has(key)&&!this.rows.get(key).partial)return;
      // 撤回（空文字）的按人中间结果不顶掉 MOSS 的临时文字，免得这一段一时什么都不显示。
      if(event.type==='transcript_partial'&&!event.text?.trim()){
        this.rows.delete(key);
        this.onText(this.text(),this.segments(true));
        return;
      }
      if(event.type==='transcript'||event.text)this.rows.delete(`live:${event.segment}`);
      // 这一段有了按人的最终转写后，MOSS 初步结果里认不出是谁的、以及已注册的人的那几行都作废（已注册的人以按人转写为准）；
      // 只保留还没注册的人的初步结果，那是他们唯一的文字。
      const enrolled=new Set(this.roster.filter(s=>s.enrolled).map(s=>s.id));
      let start=event.start??this.rows.get(key)?.start;
      for (const [id,row] of this.rows) {
        if (!row.preliminary || row.segment!==event.segment) continue;
        if (event.speaker && row.speaker===event.speaker) {
          start??=row.start;
          this.rows.delete(id);
        } else if (event.type==='transcript' && (!row.speaker || enrolled.has(row.speaker))) {
          this.rows.delete(id);
        }
      }
      this.rows.set(key,{...event,start,partial:event.type==='transcript_partial'});
      if(event.type==='transcript'&&event.text&&this.dormant?.has(this.canon(event.speaker))&&!this.purgedRows?.get(this.canon(event.speaker))?.has(key))this.wake(this.canon(event.speaker));
    }else if(event.type==='transcript_edit'&&this.rows.has(key))this.rows.set(key,{...this.rows.get(key),text:event.text});
    else if(event.type==='done'){
      // 已注册的人从第一次出现起的话服务端都会补识别；到结束还没有按人转写的初步结果，多是 MOSS 把语气声、噪声认成的零碎词，去掉。
      const enrolled=new Set(this.roster.filter(s=>s.enrolled).map(s=>s.id));
      if(enrolled.size)for(const [id,row] of this.rows)if(row.preliminary&&(!row.speaker||enrolled.has(row.speaker)))this.rows.delete(id);
    }
    // gateway_closed：服务端识别网关中途出错，发完已有结果后关闭这场会话，之后的音频不再处理：停止推送，已出的文字保留。
    // gateway_closed：服务端识别网关中途出错，发完已有结果后关闭这场会话；连接断了也一样。已出的文字保留，重开一个会话接着转写。
    else if(event.type==='error'&&(event.code==='gateway_closed'||event.fatal)){if(this.stopping){this.ok=false;this.onStatus(event.message||'多人会议服务出错；原音频仍会保存');}else this.lost();return;}
    else if(event.type==='error'){if(String(event.message||'').startsWith('known_speakers'))this.knownLoadingUntil=0;this.onStatus(event.message||'多人会议服务出错；原音频仍会保存');return;}
    else return;
    this.updateHints();
    this.onText(this.text(),this.segments(true));
    if(event.type==='transcript'||event.type==='transcript_edit')this.scheduleNames();
    // 疑似的人只在说过话后才问：没在问的时候，有人说了新的话就再看一眼。
    if(event.type==='transcript'&&!this.asking)this.renderSuspects();
  }
  // 会议服务没认出名字的人：有人说到名字（自我介绍、点名、纠正口误）时，用配置的大模型补认（见 name-finder.js），
  // 认出后立刻改显示名，并把名字加进全局热词，之后的识别更容易写对。服务端之后认出的名字优先。
  scheduleNames(){if(!window.nameFinder?.settings()||this.nameFails>=3)return;clearTimeout(this.nameTimer);this.nameTimer=setTimeout(()=>this.findNames(),2500);}
  async findNames(){
    if(this.nameBusy){this.nameAgain=true;return;}
    const lines=this.segments().filter(s=>s.final&&s.speaker&&s.text).map((s,i)=>({n:i+1,speaker:s.speaker,text:s.text,key:`${s.id}\0${s.text}`}));
    const ids=new Map([...this.ordinals].map(([id,label])=>[label,id]));
    const targets=[...new Set(lines.filter(l=>!this.name(ids.get(l.speaker))).map(l=>l.speaker))];
    const fresh=lines.filter(l=>window.nameFinder.CUE.test(l.text)&&!this.nameSeen.has(l.key));
    if(!targets.length||!fresh.length)return;
    this.nameBusy=true;
    try{
      let known=[];try{known=[...new Set((await window.peopleMemory?.all()||[]).map(p=>p.name).filter(Boolean))].slice(0,60);}catch(e){}
      const found=await window.nameFinder.find(lines,{targets,known,focus:fresh.map(l=>l.n)});
      fresh.forEach(l=>this.nameSeen.add(l.key));this.nameFails=0;
      const named=found.filter(p=>ids.get(p.speaker)&&!this.name(ids.get(p.speaker)));
      for(const p of named)this.llmNames.set(ids.get(p.speaker),p);
      if(named.length){
        this.onText(this.text(),this.segments(true));
        this.onStatus(`已从发言认出：${named.map(p=>`${formatSpeakerLabel(p.speaker)} 是「${p.name}」`).join('，')}。`);
        if(this.active&&this.session){const list=[...new Set([...named.map(p=>p.name),...(this.sentHotwords||[])])].slice(0,30);this.request('hotwords',{hotwords:list}).then(()=>{this.sentHotwords=list;}).catch(()=>{});}
      }
    }catch(e){if(++this.nameFails>=3)this.onStatus('用大模型识别姓名连续失败，本场会议不再尝试；转写不受影响。');}
    finally{this.nameBusy=false;if(this.nameAgain){this.nameAgain=false;this.scheduleNames();}}
  }
  // 大模型补认的名字，会后随人物资料保存；依据里标明来源，便于和会议服务认出的区分。
  llmEvidence(id){const p=this.llmNames.get(id);return p?{evidence:p.evidence,heard:p.heard,basis:p.basis,confidence:p.confidence,source:'client_llm'}:null;}
  // 这位说话人在本场会议里最近说的一句，供用户判断「可能是某人」时参考，不用回头翻记录。
  hasCurrentSpeech(id){
    if(this.lastLine(id))return true;
    for(const row of this.primaryRows.values())if(row.text?.trim() && row.speaker_candidate===id)return true;
    return false;
  }
  lastLine(id){let last=null;for(const row of this.rows.values())if(row.speaker===id&&row.text&&(!last||(row.start||0)>=(last.start||0)))last=row;return last?.text||'';}
  // 原地改提示里的文字，不重建按钮：转写约每 0.3 秒更新一次，重建会让正在点的按钮失效。
  updateHints(){for(const [id,el] of this.hints||[]){const line=this.lastLine(id);el.textContent=line?`最近一句：「${line}」`:'';el.hidden=!line;}}
  // 有名字才算「可以拿来问用户」的已知的人：问「像是未命名说话人吗」用户无从判断。
  namedKnown(id){const n=this.knownName(id);return n&&n!=='未命名说话人'?n:'';}
  // 会上认人（见 docs/live-recognition.md）：
  // 声音认出的已知的人不弹卡片，名字显示在发言标签上，第一次认出时状态行提示一次，认错了点名字更正（recognized / notHim）。
  // 只有「像是某位有名字的已知的人、但把握不够」且这位已经说过话时才问；一次只问一位，问题没变就不重建，只原地更新最近一句。
  renderSuspects(){
    const box=document.getElementById('meetingSuspects');if(!box)return;
    this.announced=this.announced||new Set();this.skipped=this.skipped||new Set();
    if(this.active){
      const fresh=[];
      for(const s of this.roster)if(s.known?.id&&s.known.match==='matched'&&!this.isPast(s.known.id)&&!this.notKnown.has(s.id)&&!this.announced.has(s.known.id)){this.announced.add(s.known.id);const n=this.namedKnown(s.known.id);if(n&&!fresh.includes(n))fresh.push(n);}
      if(fresh.length)this.onStatus(`认出了${fresh.map(n=>`「${n}」`).join('、')}。认错时点${fresh.length>1?'名字':'他的名字'}更正。`);
    }
    const key=s=>`${s.id}:${s.suspect.id}`;
    const pick=this.active?this.roster.find(s=>s.suspect?.id&&!s.known&&!this.isPast(s.suspect.id)&&this.namedKnown(s.suspect.id)
      &&!this.answered.has(key(s))&&!this.skipped.has(key(s))&&this.lastLine(this.canon(s.id))):null;
    const asking=pick?key(pick):'';
    const count=document.getElementById('meetingIdentityCount');
    if(count)count.textContent=this.active?String(this.roster.filter(s=>s.suspect?.id&&!s.known&&!this.isPast(s.suspect.id)&&this.namedKnown(s.suspect.id)&&!this.answered.has(key(s))&&!this.skipped.has(key(s))).length):'0';
    // 「核对身份」折叠面板：有问题要问时自动展开，没有时收起。
    if(box.parentElement?.tagName==='DETAILS'){const panel=box.parentElement;if(!pick)panel.open=false;else if(asking!==this.asking)panel.open=true;}
    if(asking===this.asking){this.updateHints();return;}
    this.asking=asking;this.hints=new Map();box.replaceChildren();box.hidden=!pick;
    if(!pick)return;
    const row=document.createElement('div'),text=document.createElement('span'),actions=document.createElement('span');
    const who=this.name(pick.id)||formatSpeakerLabel(this.short(this.canon(pick.id))),known=this.namedKnown(pick.suspect.id);
    text.className='meeting-suspect-question';actions.className='meeting-suspect-actions';
    text.textContent=`${who} 像是「${known}」吗？`;
    const button=(label,cls,onclick)=>{const b=document.createElement('button');b.type='button';b.className=cls;b.textContent=label;b.onclick=onclick;return b;};
    const answer=action=>{this.answered.add(asking);this.answerLog.push({speaker:pick.id,known:pick.suspect.id,similarity:pick.suspect.similarity??null,answer:action==='confirm_known'?'confirmed':'rejected'});this.renderSuspects();this.request(action,{speaker:pick.id,known:pick.suspect.id}).catch(e=>this.onStatus(e.message));};
    actions.append(button('是','secondary',()=>answer('confirm_known')),button('不是','secondary',()=>answer('reject_known')),
      button('先不管','quiet',()=>{this.skipped.add(asking);this.renderSuspects();}));
    const hint=document.createElement('small');hint.className='meeting-suspect-hint';this.hints.set(this.canon(pick.id),hint);
    row.append(text,actions,hint);box.append(row);
    this.updateHints();
  }
  // 发言标签上的名字是按声音认出的已知的人时，返回这位是谁；供点名字更正。
  recognized(label){
    const id=[...this.ordinals].find(([,l])=>l===String(label))?.[0];if(!id)return null;
    const s=this.roster.find(r=>this.canon(r.id)===id&&r.known?.id&&r.known.match==='matched'&&!this.isPast(r.known.id)&&!this.notKnown.has(r.id));
    return s?{speaker:s.id,known:s.known.id,name:this.knownName(s.known.id)||'已知的人',similarity:s.voiceprint?.similarity??null}:null;
  }
  // 认错了：服务端无法撤销，只保证会后不写进那位已知的人的资料，此人另存为新人物。
  notHim(label){
    const r=this.recognized(label);if(!r)return false;
    this.notKnown.add(r.speaker);this.answerLog.push({speaker:r.speaker,known:r.known,similarity:r.similarity,answer:'not_him'});
    this.renderSuspects();this.onText(this.text(),this.segments(true));
    this.onStatus(`已更正：会后不会记到「${r.name}」名下，另存为新人物。`);
    return true;
  }

  // 每人最终的声纹相似度（服务端每次更新都重算：认出的人是和自己那位的，其他人是和最像的已知的人的）、结果，
  // 以及用户当时点选的相似度；存进录音，日后用真实会议校准认人阈值（服务端日志不记相似度）。
  voiceprints(){
    const byId=new Map();
    for(const p of [...this.pastRoster,...(this.profiles||this.roster)]){const id=this.canon(p.speaker||p.id);if(id&&p.voiceprint?.id)byId.set(id,{id,known:this.isPast(p.known?.id)?this.pastRoster.find(s=>s.id===id)?.known:p.known,suspect:p.suspect,voiceprint:p.voiceprint});}
    const rows=[...byId.values()];
    const speakers=rows.map(p=>{
      const answers=this.answerLog.filter(a=>a.speaker===p.id).map(({speaker,...a})=>a);
      const outcome=this.notKnown.has(p.id)?'not_him':p.known?.match||(answers.some(a=>a.answer==='rejected')?'rejected':p.suspect?.id?'suspect':'new');
      return {label:this.short(p.id),id:p.voiceprint.id,similarity:p.voiceprint.similarity,outcome,answers};
    });
    return speakers.length?{thresholds:this.thresholds,speakers}:null;
  }
  // 控制台「说话人」卡片上的「移除」：从名单拿到「已移除」里，之后服务端再列出也过滤；移除前的文字保留，之后他说的话不显示、不保存，
  // 不进人物记忆。注册音频和记忆先留着，「加回」时原样恢复（含移除期间的话）。同时告诉本机中转让出人数上限的名额。
  removeSpeaker(id){
    if(!id||this.removedSpeakers?.has(id))return;
    const person=this.roster.find(s=>s.id===id)||{id};
    (this.removedSpeakers??=new Set()).add(id);
    (this.removedInfo??=new Map()).set(id,{person,kept:new Set([...this.rows].filter(([,row])=>this.canon(row.speaker||'')===id).map(([key])=>key))});
    this.roster=this.roster.filter(s=>s.id!==id);
    this.speakerVisibility(id,true);
    this.onSpeakers?.();
    this.onText(this.text(),this.segments(true));
  }
  // 「已移除」里的「加回」：回到名单，移除期间他说的话也显示出来。人数上限满了时加不回，返回原因。
  async restoreSpeaker(id){
    if(!this.removedInfo?.has(id))return {ok:false};
    const result=await this.speakerVisibility(id,false);
    if(result&&result.ok===false)return result;
    const {person}=this.removedInfo.get(id);
    this.removedInfo.delete(id);this.removedSpeakers.delete(id);
    const listed=this.serverRoster?.find(s=>s.id===id)||person;
    if(!this.roster.some(s=>s.id===id))this.roster=[...this.roster,listed];
    this.onSpeakers?.();
    this.onText(this.text(),this.segments(true));
    return {ok:true};
  }
  // 「已移除」里的「彻底移除」：到现在为止他的话、注册音频和记忆都丢掉，页面上看不到这个人（名单、正文、分栏都没有，也不保存）。
  // 他之后再开口（服务端还按同一个编号送来新的话），就当新出现的人加回来，只显示之后的话（receive 里 wake）。
  purgeSpeaker(id){
    if(!this.removedInfo?.has(id))return;
    this.removedInfo.delete(id);
    (this.purgedRows??=new Map()).set(id,new Set([...this.rows].filter(([,row])=>this.canon(row.speaker||row.speaker_candidate||'')===id).map(([key])=>key)));
    (this.dormant??=new Set()).add(id);  // 不再算「已移除」，但在他再开口之前不出现在名单里
    this.removedSpeakers.delete(id);
    this.speakerVisibility(id,false);  // 本机中转重新收他的话（人数上限有空位时），他再开口才能回来
    this.enrollments.delete(id);delete this.memories[id];
    this.onSpeakers?.();
    this.onText(this.text(),this.segments(true));
  }
  // 「已移除」列表：编号、名字、注册音频（试听用）、移除后又说了几句（不显示，但让人知道他还在说，可以加回）。
  removedList(){
    return [...(this.removedInfo||new Map())].map(([id,info])=>({id,label:this.short(id),name:this.name(id),audio:this.enrollments.get(id)?.audio,
      since:[...this.rows].filter(([key,row])=>!row.partial&&row.text&&this.canon(row.speaker||'')===id&&!info.kept.has(key)).length}));
  }
  // 页面上的「合并」：用户确认两个人其实是同一个人，from 并进 into（留 into 的名字和注册音频）。
  // 两个人都在当前会话里：发给服务端合并（服务端会把 from 以前的话按 into 重发）；其中有重连前的人：只在本机合并。
  // 都先在本机合并好，页面马上变；之后 from 的话也算到 into 上（alias）。
  async mergeSpeakers(from,into){
    into=this.canon(into);
    if(!from||!into||from===into)return {ok:false};
    const current=id=>this.roster.some(s=>s.id===id);
    if(this.session&&this.connected&&current(from)&&current(into)){
      try{await this.request('merge',{from_speaker:from,into_speaker:into});}
      catch{return {ok:false,reason:'服务暂时没有响应，没有合并，请稍后再试。'};}
    }
    const keep=this.enrollments.get(into),ordinal=this.ordinals.get(from);
    this.alias.set(from,into);this.absorb(from,into);
    if(keep)this.enrollments.set(into,keep);
    // 合并掉的人的编号不收回：之后新来的人用新编号（新名字），不会顶着刚合并掉的那个名字、也不会接手他的改名。
    if(ordinal&&!this.ordinals.has(from))this.ordinals.set(from,ordinal);
    (this.mergedAway??=new Set()).add(from);
    this.roster=this.roster.filter(s=>s.id!==from);this.pastRoster=this.pastRoster.filter(s=>s.id!==from);this.pastPeople.delete(from);
    this.onSpeakers?.();
    this.onText(this.text(),this.segments(true));
    return {ok:true};
  }
  // 页面上的短编号对应的完整编号（当前会话和重连前的人都算）。
  idOf(label){return [...this.roster,...this.pastRoster].map(s=>s.id).find(id=>this.short(id)===String(label))||'';}
  // 彻底移除的人又开口了：回到名单（服务端的最新名单里有他），之后的话照常显示。
  wake(id){
    if(!this.dormant?.delete(id))return;
    const listed=this.serverRoster?.find(s=>s.id===id)||{id};
    if(!this.roster.some(s=>s.id===id))this.roster=[...this.roster,listed];
    this.onSpeakers?.();
  }
  // 告诉本机中转：移除的人让出人数上限的名额、他的文字不再占位；加回时重新占一个（满了返回 {ok:false,full:true}）。
  async speakerVisibility(id,removed){
    if(!this.session)return {ok:true};
    try{return await this.request('speaker',{speaker:id,removed});}catch{return {ok:true};}
  }
  // 本次会议中已注册的人，供人物记忆保存；优先使用会议结束时的最终资料 profiles。
  // 当前会话里注册好的人，编号已换成本场原编号；被认作本场之前的人时，沿用那人原来的认人结果（已知人物或疑似）。
  sessionPeople(){
    const rows=this.profiles?this.profiles.filter(p=>p?.audio).map(p=>({speaker:p.speaker,known:p.known,suspect:p.suspect,voiceprint:p.voiceprint,name:p.name,nameEvidence:p.name_evidence,hotwords:p.hotwords,audio:p.audio,speech:p.speech}))
      :this.roster.filter(s=>this.enrollments.get(this.canon(s.id))?.audio).map(s=>{const id=this.canon(s.id),m=this.memories[id]||{},e=this.enrollments.get(id);return {speaker:s.id,known:s.known,suspect:s.suspect,voiceprint:s.voiceprint,name:m.name||s.name,nameEvidence:m.name_evidence,hotwords:m.hotwords,audio:e.audio,speech:e.speech};});
    return rows.filter(p=>!this.removedSpeakers?.has(this.canon(p.speaker))&&!this.removedSpeakers?.has(p.speaker)).map(p=>{
      const id=this.canon(p.speaker);if(id===p.speaker&&!this.isPast(p.known?.id)&&!this.isPast(p.suspect?.id))return p;
      const before=this.pastPeople.get(id);
      return {...p,speaker:id,known:this.isPast(p.known?.id)?before?.known||null:p.known,suspect:this.isPast(p.suspect?.id)?null:this.isPast(p.known?.id)?before?.suspect||null:p.suspect,name:p.name||before?.name,nameEvidence:p.name?p.nameEvidence:before?.nameEvidence||p.nameEvidence};
    });
  }
  people(){
    const all=new Map(this.pastPeople);for(const p of this.sessionPeople())all.set(p.speaker,p);
    const rows=[...all.values()];
    const out=[];
    for(const p of rows){
      const wrong=this.notKnown.has(p.speaker);
      // 标记认错的人：注册音频若仍是那位已知的人的（version 以 known- 开头），不保存；去掉来自已知资料的名字和热词。
      if(wrong&&String(this.enrollments.get(p.speaker)?.version||'').startsWith('known-'))continue;
      // 会上已回答过的疑似（是或不是）不再带到会后。
      const hotwords=(p.hotwords||[]).filter(h=>!(wrong&&h?.reason==='已知资料')).map(h=>typeof h==='string'?h:h?.word).filter(Boolean);
      // 认成了已知的人，但最终的注册音频和他已不像（服务端算的相似度低于 suspect）：多半混进了别人的声音。
      // 记下来，人物记忆不拿这段做他的注册音频（音频仍存着，录音详情里可以试听）。
      const vp=p.voiceprint,unlike=!wrong&&p.known?.id&&vp?.id===p.known.id&&Number.isFinite(vp.similarity)&&vp.similarity<(this.thresholds?.suspect??0.3)?{id:vp.id,similarity:vp.similarity}:null;
      out.push({speaker:p.speaker,label:this.short(p.speaker),answered:[...this.answered].filter(k=>k.startsWith(`${p.speaker}:`)).map(k=>k.slice(p.speaker.length+1)),knownId:wrong?null:p.known?.id||null,suspect:wrong||this.answered.has(`${p.speaker}:${p.suspect?.id}`)?null:p.suspect||null,name:wrong&&p.nameEvidence?.evidence===''?'':(p.name||this.llmNames.get(p.speaker)?.name||''),hotwords,nameEvidence:wrong&&p.nameEvidence?.evidence===''?null:(p.nameEvidence||(p.name?null:this.llmEvidence(p.speaker))),audio:p.audio,speech:p.speech||0,unlike});
    }
    return out;
  }
  // 轮询只为自己的会话服务：重连后旧会话的轮询自己退出，不动新会话的状态。
  async poll(session){
    try{
      while(this.session===session){
        const result=await this.request('poll',{},{session,timeout:20000});
        if(this.session!==session)return;
        for(const event of result.events)this.receive(event);
        if(result.finished){if(!this.stopping)this.lost();return;}
        await new Promise(resolve=>setTimeout(resolve,200));
      }
    }catch(e){if(this.session!==session)return;if(this.stopping){this.ok=false;this.onStatus(e.message);}else this.lost();}
    finally{if(this.session===session&&this.stopping){this.active=false;this.renderSuspects();}}
  }
  // 本场之前会话里注册好的人，作为已知的人交给新会话，认出后并回原编号。注册音频最短为注册门槛（readySeconds）、最长 30 秒，
  // 不合格会整批拒收，按 wav 实际长度筛（本机中转连上后还会按新会话的门槛再筛一次）。
  // 刚注册好的人也要带上：不然重连一次他就又变成「采集中」，话没人认领（11-24 测试里晚风就是这样一直没注册上）。
  carryOver(){
    const seconds=b64=>(Math.floor(String(b64).length*3/4)-44)/32000;
    return [...this.pastPeople.values()].filter(p=>p.audio&&seconds(p.audio)>=this.readySeconds&&seconds(p.audio)<=29.8)
      .map(p=>({id:p.speaker,name:p.name||this.name(p.speaker)||null,hotwords:(p.hotwords||[]).map(h=>typeof h==='string'?h:h?.word).filter(Boolean).slice(0,20),audio:p.audio}));
  }
  async openSession(){
    let known=[];try{known=await window.peopleMemory?.knownSpeakers()||[];}catch(e){if(!this.epoch&&!this.retrying)this.onStatus('人物记忆读取失败，本次按新人识别。');}
    this.knownAudio=new Map(known.map(k=>[k.id,k.audio]));
    for(const k of known)this.knownNames.set(k.id,k.name||'未命名说话人');
    const carried=this.carryOver(),list=[...carried,...known].slice(0,20);
    // 带已认识的人开会：服务端在后台算他们的声纹，本机中转在音频的空隙里分批发出；这段时间若音频稍有积压，提示的是在带入他们，不是网络慢。
    this.knownLoadingUntil=list.length?Date.now()+60000:0;
    // 线上会议服务不带大模型：用「服务与密钥 → 大模型」的设置识别姓名和热词，密钥由本机后端附上。
    const llm={endpoint:document.getElementById('conversationEndpoint')?.value.trim()||'',model:document.getElementById('conversationModel')?.value.trim()||''};
    return await this.request('start',{known:list,llm,speaker_limit:this.speakerLimit},{session:undefined,timeout:30000});
  }
  async start(stream){
    const started=await this.openSession();this.session=started.session;
    if(started.llm==='none')this.onStatus('未设置大模型，本次会议不识别姓名和热词；可在「我的 → 服务与密钥 → 大模型」填写。');
    else if(started.llm==='unreachable')this.onStatus('姓名识别需要公网可访问的 HTTPS 大模型地址，本机模型无法使用；本次会议不识别姓名和热词。');
    // 全局热词：对整场所有人生效，在送音频之前发。
    let hotwords=[];try{hotwords=await window.peopleMemory?.meetingHotwords()||[];}catch(e){}
    if(hotwords.length)await this.request('hotwords',{hotwords}).then(()=>{this.sentHotwords=hotwords;}).catch(()=>this.onStatus('全局热词发送失败，本次会议不使用。'));
    try{
      this.context=new AudioContext();await this.context.audioWorklet.addModule('/recording/pcm-worklet.js');
      this.source=this.context.createMediaStreamSource(stream);this.node=new AudioWorkletNode(this.context,'pcm-capture');
      this.mute=this.context.createGain();this.mute.gain.value=0;this.active=true;this.connected=true;this.progressAt=Date.now();
      // 音频质量只提醒、照常推送；服务出错停止后不再提醒，免得盖掉错误信息。
      this.quality=new audioQuality.LiveQuality(text=>{if(this.active&&this.ok)this.onStatus(text);});
      this.node.port.onmessage=({data})=>{
        if(data==='flushed'){this.flushed?.();return;}
        if(data instanceof ArrayBuffer)this.capture(data);
      };
      this.source.connect(this.node).connect(this.mute).connect(this.context.destination);await this.context.resume();
      this.stopSpectrum=this.quality.listen(this.context,this.source);
    }catch(e){this.connected=false;if(this.context&&this.context.state!=='closed')await this.context.close();this.request('stop').catch(()=>{});throw e;}
    this.polling=this.poll(this.session);
    this.lastFrameAt=Date.now();this.watch=setInterval(()=>this.watchAudio(),1000);
  }
  // 转写这一路自己的看守（和录音的麦克风守护 recording/mic-guard.js 配合）：
  // 6 秒没收到一帧音频（音频处理被系统打断、麦克风掉了）就提示并让麦克风守护马上查一遍；
  // 录了 3 分钟还一句能识别的话都没有（多半是麦克风离人太远、只录到杂音），提醒靠近或换麦克风。暂停录音时不算。
  watchAudio(){
    if(this.stopping)return;
    const paused=typeof document!=='undefined'&&document.body.classList.contains('recording-paused');
    if(paused){this.lastFrameAt=Date.now();return;}
    if(this.context&&this.context.state!=='running'&&this.context.state!=='closed')this.context.resume().catch(()=>{});
    const silentFor=Date.now()-this.lastFrameAt;
    if(silentFor>6000&&!this.noAudioNoted){this.noAudioNoted=true;this.onStatus('转写这几秒没收到声音，正在检查麦克风；录音时间不会中断。');window.micGuard?.check?.();}
    if(silentFor<1500&&this.noAudioNoted){this.noAudioNoted=false;this.onStatus('转写重新收到声音了。');}
    if(!this.noSpeechNoted&&this.audioSeconds>180&&!this.segments().some(part=>String(part.text||'').trim())){
      this.noSpeechNoted=true;
      this.onStatus('已经录了 3 分钟，还没听到能识别的说话声：请靠近麦克风说话，或在「麦克风」里换一个离说话人近的。');
    }
  }
  // 每 0.1 秒一块音频先进待发队列，按顺序发。积压按音频时长计（PCM 32 kB/s），最多留 BACKLOG 秒；更早的丢掉，记进「没有文字」的时长。
  // 连着但 STALL 毫秒都没有任何进展（发成功或服务端明确回「忙」），视为卡住，重开会话。按「多久没进展」判断，不按队列长短：重连后补发积压时队列本来就长。
  capture(data){
    this.lastFrameAt=Date.now();
    const pos=this.samples/16000;this.samples+=data.byteLength/2;this.audioSeconds=this.samples/16000;
    if(this.active&&this.ok)this.quality.push(data);
    this.outbox.push({data,pos});this.outboxBytes+=data.byteLength;
    while(this.outboxBytes>MeetingTranscriber.BACKLOG*32000){const lost=this.outbox.shift();this.outboxBytes-=lost.data.byteLength;this.lostSeconds+=lost.data.byteLength/32000;}
    if(this.connected&&!this.stopping&&this.outbox.length>1&&Date.now()-this.progressAt>MeetingTranscriber.STALL){this.lost();return;}
    if(this.connected&&!this.lagging&&this.outboxBytes>=2*32000){this.lagging=true;this.onStatus(Date.now()<this.knownLoadingUntil?'正在带入已认识的人，转写稍后跟上。':'网络较慢，正在补送音频，转写可能稍有延迟。');}
    this.pump();
  }
  async pump(){
    if(this.pumping||!this.connected)return;
    this.pumping=true;const session=this.session;
    try{
      while(this.connected&&this.session===session&&this.outbox.length){
        // 链路正常时一块一块立即发；落后时把连续的块拼起来发，最多 1 秒（服务端单次上限），样本位置不变。
        let count=1,bytes=this.outbox[0].data.byteLength;
        while(count<this.outbox.length&&bytes+this.outbox[count].data.byteLength<=32000)bytes+=this.outbox[count++].data.byteLength;
        const items=this.outbox.slice(0,count);
        if(this.offsetFor!==session){this.offsetFor=session;this.offset=items[0].pos;}
        const pcm=new Uint8Array(bytes);let at=0;for(const item of items){pcm.set(new Uint8Array(item.data),at);at+=item.data.byteLength;}
        let binary='';for(let i=0;i<pcm.length;i+=32768)binary+=String.fromCharCode(...pcm.subarray(i,i+32768));
        const audio=btoa(binary),busyUntil=Date.now()+30000,sentAt=Date.now();
        // 服务端回「忙」（429）明确表示这段没收下：稍等再发同一段，最多 30 秒，期间算有进展；
        // 其他失败重试 4 次，仍不行算断开，会话真断了也会由轮询发现。
        for(let attempt=0;;){
          try{await this.request('chunk',{audio},{session,timeout:10000});break;}
          catch(e){
            if(this.session!==session)throw e;
            if(e.code==='audio_backpressure'&&Date.now()<busyUntil){this.progressAt=Date.now();await new Promise(resolve=>setTimeout(resolve,200));continue;}
            if(++attempt>4)throw e;await new Promise(resolve=>setTimeout(resolve,200*attempt));
          }
        }
        if(this.session!==session)break;
        for(const item of items)if(this.outbox[0]===item){this.outbox.shift();this.outboxBytes-=item.data.byteLength;}
        this.progressAt=Date.now();
        // 补发积压时限速到实时的 2 倍：服务端要求按真实节奏推送，识别网关只能缓冲约 2 秒音频、满 2 秒就断开会话，
        // 一股脑补发会把它冲断，断了又重连、又补发（见 speaker-enroll docs/deployment.md「网关依赖」）。
        if(this.outbox.length){const wait=bytes/32000*1000/MeetingTranscriber.CATCHUP-(Date.now()-sentAt);if(wait>0)await new Promise(resolve=>setTimeout(resolve,wait));}
        if(this.lagging&&!this.outbox.length&&this.active){this.lagging=false;this.onStatus('音频已补送，正在继续转写。');}
      }
    }catch(e){if(this.session===session){if(this.stopping)this.ok=false;else this.lost();}}
    finally{this.pumping=false;if(this.connected&&this.session!==session&&this.outbox.length)this.pump();}
  }
  // 会话断了：记下这段会话里的人，通知旧会话结束（腾出服务端名额），稍后重开。
  lost(){
    if(this.stopping||!this.connected)return;
    this.connected=false;this.active=false;this.lagging=true;this.gaps++;this.lostAt=Date.now();this.lostBefore=this.lostSeconds;
    for(const p of this.sessionPeople())this.pastPeople.set(p.speaker,p);
    const kept=new Map(this.pastRoster.map(s=>[s.id,s]));
    for(const s of this.roster){const id=this.canon(s.id),before=kept.get(id);kept.set(id,before&&id!==s.id?{...before,enrolled:before.enrolled||s.enrolled,voiceprint:s.voiceprint||before.voiceprint}:{...s,id});}
    this.pastRoster=[...kept.values()];this.roster=[];this.profiles=null;
    // 旧会话直接丢弃（abort）而不是等它收尾：收尾要等服务端最多 3 分钟，期间一直占着本机最多 4 个的会话名额。
    const old=this.session;this.session=null;if(old)this.request('abort',{},{session:old,timeout:5000}).catch(()=>{});
    this.renderSuspects();this.retrying=true;
    this.onStatus('转写连接中断，正在重新连接；录音不受影响。');
    this.scheduleReconnect();
  }
  scheduleReconnect(){
    const delays=MeetingTranscriber.RETRY;clearTimeout(this.retryTimer);
    this.retryTimer=setTimeout(()=>this.reopen(),delays[Math.min(this.retry,delays.length-1)]);this.retry++;
  }
  async reopen(){
    if(this.stopping||this.connected)return;
    let started;
    try{started=await this.openSession();}catch(e){if(!this.stopping)this.scheduleReconnect();return;}
    if(this.stopping){this.request('abort',{},{session:started.session}).catch(()=>{});return;}
    this.session=started.session;this.epoch++;this.offsetFor=null;this.ok=true;this.retry=0;
    if(this.sentHotwords?.length)await this.request('hotwords',{hotwords:this.sentHotwords}).catch(()=>{});
    if(this.stopping||this.session!==started.session)return;
    this.connected=true;this.active=true;this.retrying=false;this.progressAt=Date.now();
    this.polling=this.poll(this.session);this.pump();
    const dropped=Math.round(this.lostSeconds-this.lostBefore);
    this.onStatus(dropped>0?`转写已恢复；中断期间约 ${dropped} 秒的话没有文字，原音频完整保存。`:'转写已恢复。');
  }
  // 录音详情里的转写状态：断开过就写明，不假装完整。
  gapNote(){
    if(!this.gaps)return '';
    const lost=Math.round(this.lostSeconds),tail=this.connected?'':'结束时仍在重新连接，最后一段没有文字；';
    return `转写中途断开 ${this.gaps} 次，已自动接上；${tail}${lost>0?`共约 ${lost} 秒没有文字。`:'断开前后的几句可能不全。'}`;
  }
  async stop(){
    this.stopping=true;clearInterval(this.watch);clearTimeout(this.retryTimer);this.stopSpectrum?.();clearTimeout(this.nameTimer);
    if(this.node){this.source.disconnect();if(this.context.state==='suspended')await this.context.resume();const flush=new Promise(resolve=>{this.flushed=resolve;setTimeout(resolve,500);});this.node.port.postMessage('flush');await flush;this.node.port.onmessage=null;}
    if(this.context&&this.context.state!=='closed')await this.context.close();
    if(!this.connected){
      // 结束时还没重连上：不再等，已有的文字照常保存。
      this.active=false;this.renderSuspects();this.finished=true;return false;
    }
    // 把还没发出去的音频发完（最多等 30 秒），再请服务端收尾。
    for(let waited=0;this.connected&&this.ok&&this.outbox.length&&waited<30000;waited+=50){this.pump();await new Promise(resolve=>setTimeout(resolve,50));}
    this.active=false;this.renderSuspects();
    try{await this.request('stop');}catch(e){this.ok=false;}
    let timer;const timedOut=await Promise.race([this.polling.then(()=>false),new Promise(resolve=>{timer=setTimeout(()=>resolve(true),190000);})]);clearTimeout(timer);
    if(timedOut)this.ok=false;
    this.finished=true;
    return this.ok;
  }
}
// 待发音频最多暂存的秒数（补发按 CATCHUP 倍速，30 秒积压约 30 秒追平）；补发倍速；连着时多久没有进展视为卡住（毫秒）；重连间隔（毫秒）。
// 卡住判定原来是 5 秒：电脑忙（CPU 占满）时本机送音频会慢几秒，被当成断开重连，每重连一次大家都要重新攒声音（11-24 的测试断了 3 次，晚风一直没注册上）。
// 改成 12 秒：慢一点就等它追上（积压最多 30 秒不丢），真断了照样重连。
MeetingTranscriber.BACKLOG=30;MeetingTranscriber.CATCHUP=2;MeetingTranscriber.STALL=12000;MeetingTranscriber.RETRY=[2000,5000,10000,30000,60000];
