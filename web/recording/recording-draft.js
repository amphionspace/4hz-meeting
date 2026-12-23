'use strict';
// 录音边录边存（见 docs/all-day-recording.md）：录音期间每 10 秒把新录的音频写成一块存进本地库，App 被杀也最多丢最后十几秒；
// 正常结束时把各块拼成完整音频，和正式录音在同一个事务里写入、删掉草稿。下次打开时，没人在录的草稿自动恢复成录音。
(function(root){
  const STORES=['drafts','draftChunks'];
  // 界面文字：页面里有 t()（web/core/i18n.js）就按当前语言取，否则（单独加载时）用中文原文。
  const tr=(zh,vars)=>typeof root.t==='function'?root.t(zh,vars):zh.replace(/\{(\w+)\}/g,(all,name)=>vars&&name in vars?String(vars[name]):all);
  const request=req=>new Promise((resolve,reject)=>{req.onsuccess=()=>resolve(req.result);req.onerror=()=>reject(req.error);});
  const done=tx=>new Promise((resolve,reject)=>{tx.oncomplete=resolve;tx.onabort=tx.onerror=()=>reject(tx.error||new Error('保存失败'));});
  // 本地库第 2 版：加草稿表和音频块表（键为 [录音 id, 序号]）。
  function upgrade(db){
    if(!db.objectStoreNames.contains('recordings'))db.createObjectStore('recordings',{keyPath:'id'});
    if(!db.objectStoreNames.contains('drafts'))db.createObjectStore('drafts',{keyPath:'id'});
    if(!db.objectStoreNames.contains('draftChunks'))db.createObjectStore('draftChunks',{keyPath:['draft','seq']});
  }
  // Mac 版 WKWebView：从本地库读出的音频原样再写入会坏掉（见 recording-speakers.js 的 fresh），拼接前先复制成内存里的新副本。
  const webkit=()=>{const ua=root.navigator?.userAgent||'';return /AppleWebKit/.test(ua)&&!/Chrome|Chromium|ArkWeb|HarmonyOS|OpenHarmony/.test(ua);};
  const lockName=id=>`fourhz-draft-${id}`;
  const locks=()=>root.navigator?.locks&&typeof root.navigator.locks.request==='function'?root.navigator.locks:null;

  class Draft{
    constructor(db,meta){this.db=db;this.id=meta.id;this.meta={...meta};this.seq=0;this.pending=[];this.writing=null;this.failed=false;}
    // 开始：写入草稿记录，并持有一把锁，表示这场录音正在进行（页面关闭或进程退出时浏览器自动释放）。
    async begin(){
      const l=locks();
      if(l)await new Promise(resolve=>{l.request(lockName(this.id),()=>{resolve();return new Promise(release=>{this.release=release;});}).catch(()=>resolve());});
      await this.save();
    }
    push(blob){if(blob?.size)this.pending.push(blob);}
    // 把攒下的音频写成一块，同时更新快照（时长、转写）。写不进去时留在内存里，下次连同新的一起再试。
    async flush(snapshot={}){
      if(this.writing)return this.writing;
      this.writing=(async()=>{
        const parts=this.pending.splice(0),blob=parts.length?new Blob(parts,{type:this.meta.mimeType||parts[0].type||'audio/webm'}):null;
        Object.assign(this.meta,snapshot,{updated:Date.now()});
        try{
          const tx=this.db.transaction(STORES,'readwrite');
          if(blob)tx.objectStore('draftChunks').put({draft:this.id,seq:this.seq,audio:blob});
          tx.objectStore('drafts').put(this.meta);
          await done(tx);if(blob)this.seq++;
          if(this.failed){this.failed=false;this.onRecover?.();}
        }catch(e){this.pending.unshift(...parts);if(!this.failed){this.failed=true;this.onFail?.(e);}}
      })().finally(()=>{this.writing=null;});
      return this.writing;
    }
    save(){const tx=this.db.transaction('drafts','readwrite');tx.objectStore('drafts').put({...this.meta,updated:Date.now()});return done(tx);}
    end(){this.release?.();this.release=null;}
  }

  async function chunksOf(db,id){
    const tx=db.transaction('draftChunks'),range=IDBKeyRange.bound([id,0],[id,Infinity]);
    return (await request(tx.objectStore('draftChunks').getAll(range))).sort((a,b)=>a.seq-b.seq).map(c=>c.audio);
  }
  // 各块按顺序拼成完整音频；内存里还没写下的部分接在最后。
  async function assemble(db,id,type,tail=[]){
    let parts=await chunksOf(db,id);
    if(webkit())parts=await Promise.all(parts.map(async b=>new Blob([await b.arrayBuffer()],{type:b.type})));
    return new Blob([...parts,...tail],{type:type||parts[0]?.type||tail[0]?.type||'audio/webm'});
  }
  function removeDraft(tx,id){
    tx.objectStore('drafts').delete(id);
    tx.objectStore('draftChunks').delete(IDBKeyRange.bound([id,0],[id,Infinity]));
  }
  // 正式录音写入和删草稿在同一个事务里：要么都成，要么草稿留着下次恢复。
  async function commit(db,item,id){
    const tx=db.transaction(['recordings',...STORES],'readwrite');
    tx.objectStore('recordings').put(item);removeDraft(tx,id);await done(tx);
  }
  async function discard(db,id){const tx=db.transaction(STORES,'readwrite');removeDraft(tx,id);await done(tx);}
  // 没人在录的草稿：有锁机制时看锁是否有人持有；没有时退回到「60 秒以上没更新」。
  async function orphans(db,activeId=null){
    const all=await request(db.transaction('drafts').objectStore('drafts').getAll());
    const l=locks();let held=null;
    if(l&&typeof l.query==='function'){try{held=new Set(((await l.query()).held||[]).map(x=>x.name));}catch(e){held=null;}}
    return all.filter(d=>d.id!==activeId&&(held?!held.has(lockName(d.id)):Date.now()-(d.updated||0)>60000));
  }
  // 把意外中断的草稿恢复成录音；返回恢复的录音。
  async function recover(db,activeId=null){
    const out=[];
    for(const d of await orphans(db,activeId)){
      const audio=await assemble(db,d.id,d.mimeType);
      if(!audio.size){await discard(db,d.id);continue;}
      const at=Math.max(0,Math.round((d.duration||0)/1000)),clock=tr('{m} 分 {s} 秒',{m:Math.floor(at/60),s:at%60});
      const item={id:d.id,name:tr('{name}（已恢复）',{name:d.name||tr('录音')}),created:d.created,duration:d.duration||0,audio,speakerNames:d.speakerNames||{},
        transcript:d.transcript||'',segments:d.segments||[],turns:d.turns||[],recovered:true,
        transcriptStatus:d.transcribing?tr('录音意外中断，已恢复到 {clock}；转写到中断时为止。',{clock}):tr('录音意外中断，已恢复到 {clock}。',{clock})};
      await commit(db,item,d.id);out.push(item);
    }
    return out;
  }
  // 申请持久存储，降低浏览器在空间紧张时清掉录音的可能；拿不到也不影响使用。
  async function persist(){try{return await root.navigator?.storage?.persist?.();}catch(e){return false;}}
  // 剩余空间（字节），拿不到时为 null。
  async function free(){try{const e=await root.navigator?.storage?.estimate?.();return e&&e.quota?Math.max(0,e.quota-(e.usage||0)):null;}catch(e){return null;}}

  root.recordingDraft={upgrade,Draft,assemble,commit,discard,orphans,recover,persist,free,STORES};
})(typeof window!=='undefined'?window:globalThis);
