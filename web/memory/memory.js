'use strict';
(() => {
  let recordings=[], busy=false, timer=null, scheduled=false;
  const dailyCache=new Map(), failed=new Set(), derivedMemory=new Map();
  let memoryDb;
  const memoryReady=new Promise((resolve,reject)=>{const req=indexedDB.open('fourhz-memory',1);req.onupgradeneeded=()=>req.result.createObjectStore('memory',{keyPath:'id'});req.onerror=()=>reject(req.error);req.onsuccess=async()=>{memoryDb=req.result;try{for(const entry of await request(memoryDb.transaction('memory').objectStore('memory').getAll()))derivedMemory.set(entry.id,entry);resolve();}catch(error){reject(error);}};});
  const content=item=>String(item.transcript || (item.segments||[]).map(x=>x.text||'').join(' ') || '').trim();
  function withMemory(item){const data=derivedMemory.get(item.id);return data&&data.source===content(item)?{...item,memoryTopics:data.memoryTopics||null,memoryWork:data.memoryWork||null}:item;}
  async function memoryRecords(){await memoryReady;return (await records()).map(withMemory);}
  async function saveDerived(item,source,values){await memoryReady;const current=await request(database.transaction('recordings').objectStore('recordings').get(item.id));if(!current||content(current)!==source)throw Error('录音转写已变更');const entry={id:item.id,source,...values},tx=memoryDb.transaction('memory','readwrite');tx.objectStore('memory').put(entry);await done(tx);derivedMemory.set(item.id,entry);}
  const dayKey=t=>{const d=new Date(t);return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`;};
  const dayLabel=t=>new Date(t).toLocaleDateString('zh-CN',{year:'numeric',month:'long',day:'numeric',weekday:'long'});
  const time=t=>new Date(t).toLocaleTimeString('zh-CN',{hour:'2-digit',minute:'2-digit',hour12:false});
  const valid=item=>item.memoryTopics?.version===1 && item.memoryTopics.source===content(item) && Array.isArray(item.memoryTopics.topics) ? item.memoryTopics.topics : null;
  const pending=item=>/等待|正在|收尾/.test(item.transcriptStatus||'');
  const node=(tag,cls,text)=>{const e=document.createElement(tag);if(cls)e.className=cls;if(text!=null)e.textContent=text;return e;};
  function fragments(item){const found=valid(item);return found?.length?found.map((topic,index)=>({item,topic,index,created:item.created+(Number.isFinite(topic.at)?topic.at*1000:0)})):[{item,topic:null,index:0,created:item.created}];}
  const title=entry=>entry.topic?.title || entry.item.name || '录音';
  const preview=entry=>entry.topic?.summary || (content(entry.item)?(configured()?'正在等待整理话题与摘要。':'配置大模型后会自动整理话题与摘要。'):entry.item.transcriptStatus || '暂无转写，原声仍可回听。');
  const signature=group=>JSON.stringify(group.map(x=>[x.id,content(x),valid(x)]));
  function daily(group){const value=dailyCache.get(dayKey(group[0].created));return value?.source===signature(group)?value.data:null;}
  function openItem(entry){request(database.transaction('recordings').objectStore('recordings').get(entry.item.id)).then(latest=>{if(latest){openDetail(withMemory(latest),entry.topic?entry.index:null);}else render();}).catch(()=>showMessage('无法打开记忆，请重试。'));}
  function entries(group){return group.flatMap(fragments).sort((a,b)=>b.created-a.created || a.index-b.index);}
  // 以「一场会议 = 一条录音」为单位：会议卡片列出参会人和按话题整理的记忆，按天倒序，搜索覆盖全部日期。
  const expanded=new Set(),TOPIC_LIMIT=4;
  function participants(item){const names=new Map();for(const s of item.segments||[])if(s?.speaker&&!names.has(s.speaker))names.set(s.speaker,window.peopleMemory.nameIn(item,s,{fallback:''}));const named=[...new Set([...names.values()].filter(Boolean))],unnamed=[...names.values()].filter(x=>!x).length;return named.join('、')+(unnamed?`${named.length?' 等 ':''}${named.length+unnamed} 人`:'');}
  // 未改名的录音（默认名含日期时间）不重复显示日期，标题用「多人会议」，内容看下方话题。
  const meetingTitle=item=>!item.name||/^录音 \d/.test(item.name)?(new Set((item.segments||[]).map(s=>s?.speaker).filter(Boolean)).size>1?'多人会议':'录音'):item.name;
  window.renderMemories=function(list){
    list=list.map(withMemory);recordings=list;const host=$('all');host.replaceChildren();const q=$('memorySearch').value.trim().toLowerCase(),has=v=>String(v||'').toLowerCase().includes(q);
    const shown=[];for(const item of [...list].sort((a,b)=>b.created-a.created)){const all=fragments(item),people=participants(item);let rows=all;if(q){rows=all.filter(e=>[title(e),preview(e),e.topic?.sourceText].some(has));if(!rows.length&&![item.name,meetingTitle(item),people,content(item)].some(has))continue;if(!rows.length)rows=all;}shown.push({item,people,all,rows});}
    if(!shown.length){const empty=node('div','memory-empty');empty.append(node('strong','',q?'没有匹配的会议':'还没有会议记忆'),node('p','',q?'试试人名、话题或会上说过的话。':'用「多人会议」录一场会，结束后会自动整理到这里。'));host.append(empty);if(!busy)schedule();return;}
    const days=new Map();for(const m of shown){const key=dayKey(m.item.created);if(!days.has(key))days.set(key,[]);days.get(key).push(m);}
    for(const [key,group] of days){const section=node('section','memory-day'),head=node('div','memory-day-heading'),dayItems=list.filter(x=>dayKey(x.created)===key),summary=daily(dayItems);head.append(node('h3','',dayLabel(group[0].item.created)),node('span','',`${dayItems.length} 场会议`));section.append(head);
      if(summary){const dayButton=node('button','memory-day-summary');dayButton.type='button';dayButton.append(node('small','','全天总结'),node('span','',`${summary.title}：${summary.summary}`));dayButton.onclick=()=>openDay(key);section.append(dayButton);}
      for(const {item,people,all,rows} of group){const card=node('article','memory-meeting'),top=node('button','memory-meeting-head'),body=node('span','memory-row-body');top.type='button';body.append(node('strong','',meetingTitle(item)),node('span','',[duration(item.duration),people,all[0].topic?`${all.length} 个话题`:''].filter(Boolean).join(' · ')));top.append(node('time','memory-time',time(item.created)),body,node('span','memory-row-action','查看'));top.onclick=()=>openItem(all[0]);card.append(top);
        const limit=q||expanded.has(item.id)?rows.length:TOPIC_LIMIT;
        for(const entry of rows.slice(0,limit)){const row=node('button','memory-row');row.type='button';const text=node('span','memory-row-body');text.append(node('strong','',entry.topic?title(entry):(configured()?'待整理':(entry.item.name||'录音'))),node('span','',preview(entry)));row.append(node('time','memory-time',time(entry.created)),text,node('span','memory-row-action','查看'));row.onclick=()=>openItem(entry);card.append(row);}
        if(rows.length>limit){const more=node('button','memory-more',`展开其余 ${rows.length-limit} 个话题`);more.type='button';more.onclick=()=>{expanded.add(item.id);window.renderMemories(recordings);};card.append(more);}
        section.append(card);}
      host.append(section);
    }if(!busy)schedule();
  };
  function card(heading){const e=node('section','memory-detail-section');e.append(node('h3','',heading));return e;}
  function bullets(values){const ul=node('ul','memory-bullets');for(const value of values)ul.append(node('li','',value));return ul;}
  function openDay(key){const group=recordings.filter(x=>dayKey(x.created)===key);if(!group.length){$('historyNav').click();return;}const result=daily(group),all=entries(group),host=$('dailyContent');host.replaceChildren();const hero=node('div','memory-hero');hero.append(node('span','',`${dayLabel(group[0].created)} · 全天总结`),node('h2','',result?.title || '回顾这一天'),node('p','',result?.summary || '当天摘要尚未生成，请检查模型设置。'));host.append(hero);const themes=card('当天主题');themes.append(result?.points?.length?bullets(result.points):node('p','memory-muted','暂无已整理的主题。'));host.append(themes);const fragmentsCard=card(`当天记忆碎片 · ${all.length} 条`);for(const entry of all.reverse()){const row=node('button','daily-fragment');row.type='button';row.append(node('time','',time(entry.created)),node('span','',title(entry)),node('span','memory-row-action','查看'));row.onclick=()=>openItem(entry);fragmentsCard.append(row);}host.append(fragmentsCard);showPage('dailyPage');}
  $('dailyBack').onclick=()=>$('historyNav').click();$('memorySearch').addEventListener('input',()=>window.renderMemories(recordings));
  let mapObserver=null;
  function drawMemoryMap(host,data,groups){
    if(mapObserver)mapObserver.disconnect();host.replaceChildren();
    const viewport=node('div','memory-map-viewport'),canvas=node('div','memory-map-canvas'),root=node('div','map-root',data.title),branches=node('div','map-branches');
    const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.classList.add('memory-map-lines');svg.setAttribute('aria-hidden','true');
    const colors=['#5278d3','#6eaa8f','#e0a150','#bf80b2','#7f91c9','#d58072','#7badae','#b59b5f'];

    groups.forEach((group,i)=>{const section=node('div','map-group'),label=node('div','map-group-label',group.title),leaves=node('div','map-leaves');label.style.setProperty('--branch-color',colors[i%colors.length]);group.values.forEach((value,j)=>{const leaf=node('div','map-leaf',value);leaf.style.setProperty('--branch-color',colors[(i+j)%colors.length]);leaves.append(leaf);});section.append(label,leaves);branches.append(section);});
    canvas.append(svg,root,branches);viewport.append(canvas);host.append(viewport);
    const draw=()=>{if(!canvas.isConnected||host.hidden)return;const frame=canvas.getBoundingClientRect(),w=canvas.scrollWidth,h=canvas.scrollHeight;svg.setAttribute('width',w);svg.setAttribute('height',h);svg.setAttribute('viewBox',`0 0 ${w} ${h}`);svg.replaceChildren();const connect=(from,to,color,width)=>{const a=from.getBoundingClientRect(),b=to.getBoundingClientRect(),x1=a.right-frame.left,y1=a.top-frame.top+a.height/2,x2=b.left-frame.left,y2=b.top-frame.top+b.height/2,dx=(x2-x1)*0.5,path=document.createElementNS('http://www.w3.org/2000/svg','path');path.setAttribute('d',`M ${x1} ${y1} C ${x1+dx} ${y1}, ${x2-dx} ${y2}, ${x2} ${y2}`);path.setAttribute('fill','none');path.setAttribute('stroke',color);path.setAttribute('stroke-width',width);path.setAttribute('stroke-linecap','round');svg.append(path);};[...branches.children].forEach((group,i)=>{const label=group.querySelector('.map-group-label');connect(root,label,colors[i%colors.length],4);[...group.querySelectorAll('.map-leaf')].forEach((leaf,j)=>connect(label,leaf,colors[(i+j)%colors.length],2.5));});};
    if(typeof ResizeObserver!=='undefined'){mapObserver=new ResizeObserver(draw);mapObserver.observe(canvas);mapObserver.observe(branches);}host._drawMemoryMap=draw;
  }
  window.renderMemoryDetail=function(item){const index=window.activeMemoryTopic, topics=valid(item),data=Number.isInteger(index)?topics?.[index]:null,host=$('memorySummary'),map=$('memoryMap');host.replaceChildren();map.replaceChildren();map._context=null;mapRequestId++;$('memoryTextTab').setAttribute('aria-pressed','true');$('memoryMapTab').setAttribute('aria-pressed','false');$('memoryMapExport').hidden=true;$('memoryMapExport').disabled=!data;host.hidden=false;map.hidden=true;
    if(data){$('detailTitle').textContent=data.title;$('detailMeta').textContent=`${date(item.created+(Number.isFinite(data.at)?data.at*1000:0))} · ${duration(item.duration)}${data.at==null?' · 时间为录音开始时间':''}`;host.append(node('p','memory-summary-text',data.summary));if(data.points.length)host.append(bullets(data.points));map._context={itemId:item.id,index,source:data.sourceText||content(item),data};map._drawMemoryMap=null;map.append(node('p','memory-muted','脑图正在后台自动整理，稍后可在这里查看。'));$('memoryMapExport').disabled=true;const safeTitle=data.title.replace(/[\\/:*?\"<>|\x00-\x1f]/g,' ').replace(/\s+/g,' ').trim().replace(/[. ]+$/,'').slice(0,100)||'记忆';map._exportName=`${safeTitle}_${dayKey(item.created+(Number.isFinite(data.at)?data.at*1000:0))}.png`;}else{host.append(node('p','memory-muted',content(item)?(configured()?'摘要等待自动整理，或请检查模型设置。':'配置大模型后会自动生成摘要（设置 → 服务与密钥 → 大模型）。'):'暂无转写文字，无法生成摘要。'));map.append(node('p','memory-muted',configured()?'生成摘要后可查看脑图。':'配置大模型、生成摘要后可查看脑图。'));}
  };
  $('memoryTextTab').onclick=()=>{$('memoryMapExport').hidden=true;$('memorySummary').hidden=false;$('memoryMap').hidden=true;$('memoryTextTab').setAttribute('aria-pressed','true');$('memoryMapTab').setAttribute('aria-pressed','false');};$('memoryMapTab').onclick=()=>{$('memoryMapExport').hidden=false;$('memorySummary').hidden=true;$('memoryMap').hidden=false;$('memoryTextTab').setAttribute('aria-pressed','false');$('memoryMapTab').setAttribute('aria-pressed','true');if($('memoryMap')._context)loadStructuredMap($('memoryMap')._context);else requestAnimationFrame(()=>$('memoryMap')._drawMemoryMap?.());};
  $('memoryMapExport').onclick=()=>{
    const host=$('memoryMap'),canvasNode=host.querySelector('.memory-map-canvas');if(!canvasNode)return;host._drawMemoryMap?.();
    try{const width=Math.ceil(canvasNode.scrollWidth),height=Math.ceil(canvasNode.scrollHeight),scale=Math.min(2,8192/width,8192/height,Math.sqrt(32000000/(width*height)));if(scale<0.25)throw Error('脑图过大，无法导出。');const canvas=document.createElement('canvas');canvas.width=Math.ceil(width*scale);canvas.height=Math.ceil(height*scale);const ctx=canvas.getContext('2d');ctx.scale(scale,scale);ctx.fillStyle='#ffffff';ctx.fillRect(0,0,width,height);const svg=canvasNode.querySelector('svg');for(const path of svg.querySelectorAll('path')){ctx.strokeStyle=path.getAttribute('stroke');ctx.lineWidth=Number(path.getAttribute('stroke-width'));ctx.lineCap='round';ctx.stroke(new Path2D(path.getAttribute('d')));}
      const frame=canvasNode.getBoundingClientRect(),nodes=canvasNode.querySelectorAll('.map-root,.map-group-label,.map-leaf');for(const el of nodes){const r=el.getBoundingClientRect(),x=r.left-frame.left,y=r.top-frame.top,root=el.classList.contains('map-root'),group=el.classList.contains('map-group-label'),style=getComputedStyle(el),color=style.getPropertyValue('--branch-color').trim();ctx.fillStyle=root?'#405fa9':group?color:style.backgroundColor;ctx.beginPath();ctx.roundRect(x,y,r.width,r.height,root?14:11);ctx.fill();if(!root&&!group){ctx.fillStyle=color;ctx.beginPath();ctx.roundRect(x,y,5,r.height,[11,0,0,11]);ctx.fill();}ctx.fillStyle=root||group?'#ffffff':'#33445d';ctx.font=`${root||group?'700':'400'} ${style.fontSize} ${style.fontFamily}`;ctx.textBaseline='middle';const max=r.width-(root?40:34),lines=[];let line='';for(const character of Array.from(el.textContent)){const next=line+character;if(line&&ctx.measureText(next).width>max){lines.push(line);line=character;}else line=next;}if(line)lines.push(line);const lineHeight=parseFloat(style.lineHeight)||parseFloat(style.fontSize)*1.6,start=y+r.height/2-(lines.length-1)*lineHeight/2;lines.forEach((text,i)=>ctx.fillText(text,x+(root?20:17),start+i*lineHeight));}
      canvas.toBlob(blob=>{if(!blob){showMessage('图片导出失败，请重试。');return;}const url=URL.createObjectURL(blob),a=document.createElement('a');a.href=url;a.download=host._exportName||'记忆脑图.png';a.click();setTimeout(()=>URL.revokeObjectURL(url),10000);},'image/png');
    }catch(error){showMessage(error.message||'图片导出失败，请重试。');}
  };
  let mapDb,mapRequestId=0;
  const mapReady=new Promise((resolve,reject)=>{const req=indexedDB.open('fourhz-mindmaps',1);req.onupgradeneeded=()=>req.result.createObjectStore('maps',{keyPath:'key'});req.onerror=()=>reject(req.error);req.onsuccess=()=>{mapDb=req.result;resolve();};});
  // A single shared job per source lets the background worker and the detail view
  // cooperate without cancelling work when the user navigates elsewhere.
  const mapJobs=new Map();let mapTimer=null,mapWorking=false;
  const mapKey=context=>`${context.itemId}:${context.index}`;
  async function mapEntry(key){await mapReady;return request(mapDb.transaction('maps').objectStore('maps').get(key));}
  async function putMap(entry){const tx=mapDb.transaction('maps','readwrite');tx.objectStore('maps').put(entry);await done(tx);}
  function scheduleMaps(delay=300){if(mapTimer)clearTimeout(mapTimer);mapTimer=setTimeout(()=>{mapTimer=null;processMaps();},delay);}
  async function generateMap(context,force=false){
    const key=mapKey(context),jobKey=key+'\0'+context.source;
    if(mapJobs.has(jobKey))return mapJobs.get(jobKey);
    const job=(async()=>{
      let old=await mapEntry(key);
      if(old?.version===1&&old.source===context.source&&Array.isArray(old.groups)&&old.groups.length)return old.groups;
      if(!configured())throw Error('模型服务尚未配置');
      if(!force&&old?.source===context.source&&old.nextAttempt>Date.now())throw Error('等待自动重试');
      const source=context.source,chunks=[];for(let pos=0;pos<source.length;pos+=2000)chunks.push(source.slice(pos,pos+2000));
      if(!chunks.length)throw Error('没有可整理的话题内容');
      let progress=old?.source===source&&old.version===2?old:{key,version:2,source,groups:[],next:0,attempts:0};
      try{
        for(let start=progress.next;start<chunks.length;start+=5){
          const batch=chunks.slice(start,start+5),result=await callModel(batch.map((text,i)=>({source:`资料 ${start+i+1}`,text})),`请将整段转写完整整理为思维导图。识别所有有实际意义的主题要点；每个要点下用若干条详细说明概括相关事实、原因、数字、例子或后续安排。覆盖全部资料，不遗漏重要信息；去除口头重复和无意义语气，避免粘贴未经整理的逐字转写，不编造。只返回 JSON 数组，例如 [{"title":"要点标题","details":["详细说明一","详细说明二"]}]。`);
          if(!Array.isArray(result)||!result.length)throw Error('模型未返回有效的脑图结构');
          const groups=result.map(branch=>{if(typeof branch?.title!=='string'||!branch.title.trim()||!Array.isArray(branch.details))throw Error('模型返回的脑图结构不完整');const values=branch.details.filter(x=>typeof x==='string'&&x.trim()).map(x=>x.trim());if(!values.length)throw Error('模型未提供要点的详细说明');return {title:branch.title.trim(),values};});
          progress={...progress,groups:progress.groups.concat(groups),next:start+batch.length,attempts:0,nextAttempt:0};await putMap(progress);
        }
        // Do not overwrite newer work if a transcript or its topic list changed.
        const current=(await memoryRecords()).find(item=>item.id===context.itemId),topic=current&&valid(current)?.[context.index];
        if(!topic||(topic.sourceText||content(current))!==source)throw Error('话题内容已更新');
        await putMap({key,version:1,source,groups:progress.groups});return progress.groups;
      }catch(error){const attempts=(progress.attempts||0)+1;await putMap({...progress,attempts,nextAttempt:Date.now()+Math.min(1800000,15000*2**Math.min(attempts-1,7)),error:String(error?.message||'整理失败').slice(0,200)});throw error;}
    })();mapJobs.set(jobKey,job);try{return await job;}finally{mapJobs.delete(jobKey);}
  }
  async function processMaps(){
    if(mapWorking)return;mapWorking=true;let next=Date.now()+60000;
    try{
      if(!configured())return;
      const items=await memoryRecords();
      for(const item of items){for(const [index,data] of (valid(item)||[]).entries()){
        const context={itemId:item.id,index,source:data.sourceText||content(item),data},entry=await mapEntry(mapKey(context));
        if(entry?.version===1&&entry.source===context.source&&entry.groups?.length)continue;
        if(entry?.source===context.source&&entry.nextAttempt>Date.now()){next=Math.min(next,entry.nextAttempt);continue;}
        try{const groups=await generateMap(context);const host=$('memoryMap'),view=host._context;if(view&&view.itemId===context.itemId&&view.index===context.index&&view.source===context.source&&!host.hidden){drawMemoryMap(host,view.data,groups);$('memoryMapExport').disabled=false;requestAnimationFrame(()=>host._drawMemoryMap?.());}}catch(_){const failedEntry=await mapEntry(mapKey(context));if(failedEntry?.nextAttempt)next=Math.min(next,failedEntry.nextAttempt);}
      }}
    }catch(_){/* Storage or model availability will be checked again. */}
    finally{mapWorking=false;scheduleMaps(Math.max(1000,next-Date.now()));}
  }
  async function loadStructuredMap(context){
    const host=$('memoryMap');if(host._context!==context)return;const token=++mapRequestId;$('memoryMapExport').disabled=true;host.replaceChildren(node('p','memory-muted','正在自动整理脑图，请稍候…'));
    try{const groups=await generateMap(context);if(host._context!==context||token!==mapRequestId)return;drawMemoryMap(host,context.data,groups);$('memoryMapExport').disabled=false;requestAnimationFrame(()=>host._drawMemoryMap?.());}
    catch(error){if(host._context!==context||token!==mapRequestId)return;host.replaceChildren(node('p','memory-muted',`${error.message||'脑图整理暂未完成'}，系统会自动重试。`));scheduleMaps(1000);}
  }
  async function callModel(excerpts,question){const controller=new AbortController(),timeout=setTimeout(()=>controller.abort(),120000);try{const response=await fetch('/api/conversation-answer',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({endpoint:$('conversationEndpoint').value.trim(),model:$('conversationModel').value.trim(),question,history:[],excerpts}),signal:controller.signal});if(!response.ok)throw Error('模型服务不可用');const data=await response.json(),raw=String(data.text||'').replace(/```(?:json)?/gi,'').trim();try{return JSON.parse(raw);}catch(_){const match=raw.match(/\[[\s\S]*\]|\{[\s\S]*\}/);if(!match)throw Error('模型返回格式不正确');return JSON.parse(match[0]);}}catch(error){if(error.name==='AbortError')throw Error('模型请求超时');throw error;}finally{clearTimeout(timeout);}}
  function units(item){const text=content(item),parts=[];let pos=0;while(pos<text.length){let end=Math.min(pos+300,text.length);const slice=text.slice(pos,end);if(text.length<=1200){const match=/[。！？!?\n]/.exec(slice);if(match)end=pos+match.index+1;}else if(end<text.length){const boundary=Math.max(...['。','！','？','!','?','\n'].map(c=>slice.lastIndexOf(c)));if(boundary>=100)end=pos+boundary+1;}parts.push({text:text.slice(pos,end),start:pos});pos=end;}return parts;}
  function offsetFor(item,pos){const segs=(item.segments||[]).filter(x=>x?.text);if(!segs.length||!Number.isFinite(segs[0].at))return null;let cursor=0;const raw=content(item);for(const seg of segs){const found=raw.indexOf(seg.text,cursor);if(found<0)return null;if(pos>=found&&pos<found+seg.text.length)return Number.isFinite(seg.at)?seg.at:null;cursor=found+seg.text.length;}return null;}
  function normalize(x){if(!x||typeof x.title!=='string'||!x.title.trim()||typeof x.summary!=='string'||!x.summary.trim()||!Array.isArray(x.points))throw Error('模型摘要不完整');return {title:x.title.trim().slice(0,150),summary:x.summary.trim().slice(0,1200),points:x.points.filter(p=>typeof p==='string'&&p.trim()).slice(0,12).map(p=>p.trim().slice(0,500))};}
  async function extractTopicBatch(item,batch){
    const excerpts=batch.map((p,i)=>({source:`片段 ${i+1}`,text:p.text}));let lastError;
    for(let attempt=0;attempt<3;attempt++){try{const response=await callModel(excerpts,'请按原文顺序识别话题变化，将相邻片段分为一个或多个记忆。每个片段必须且只能归入一个连续话题，不要编造。只返回 JSON 数组，每项格式：{"from":1,"to":2,"title":"简短标题","summary":"摘要","points":["要点"]}。from 和 to 是片段编号（从1开始，包含两端）。');if(!Array.isArray(response)||!response.length)throw Error('模型话题格式不正确');let next=1;const topics=[];for(const x of response){if(!Number.isInteger(x.from)||!Number.isInteger(x.to)||x.from!==next||x.to<x.from||x.to>batch.length)throw Error('模型话题范围不完整');const data=normalize(x),selected=batch.slice(x.from-1,x.to);topics.push({...data,at:offsetFor(item,selected[0].start),sourceText:selected.map(p=>p.text).join('')});next=x.to+1;}if(next!==batch.length+1)throw Error('模型遗漏转写片段');return topics;}catch(error){lastError=error;}}
    if(lastError?.message==='模型服务不可用')throw lastError;
    if(batch.length>1){const middle=Math.ceil(batch.length/2);return [...await extractTopicBatch(item,batch.slice(0,middle)),...await extractTopicBatch(item,batch.slice(middle))];}
    try{const data=await summarize(batch[0].text);return [{...data,at:offsetFor(item,batch[0].start),sourceText:batch[0].text}];}catch(_){throw lastError;}
  }
  async function splitTopics(item){
    const source=content(item),parts=units(item),work=item.memoryWork?.version===2&&item.memoryWork.source===source?item.memoryWork:null;
    let result=work?.topics||[],first=work?.next||0;if(!Number.isInteger(first)||first<0||first>parts.length||(first!==parts.length&&first%10!==0)){first=0;result=[];}
    for(let start=first;start<parts.length;start+=10){const batch=parts.slice(start,start+10);$('memoryStatus').textContent=`正在整理「${item.name||'录音'}」：第 ${Math.floor(start/10)+1}/${Math.ceil(parts.length/10)} 段…`;const topics=await extractTopicBatch(item,batch);result=result.concat(topics);
      await saveDerived(item,source,{memoryWork:{version:2,source,next:start+batch.length,topics:result}});
    }return result;
  }
  async function summarize(text){let parts=[];for(let i=0;i<text.length;i+=2000)parts.push(text.slice(i,i+2000));while(parts.length>1){const next=[];for(let i=0;i<parts.length;i+=10){const result=normalize(await callModel(parts.slice(i,i+10).map((text,j)=>({source:`资料 ${j+1}`,text})),'提炼全部资料，返回 JSON 对象：{"title":"标题","summary":"摘要","points":["要点"]}。不编造事实。'));next.push(JSON.stringify(result));}parts=next;}return normalize(await callModel([{source:'当天记忆',text:parts[0]}],'根据当天全部记忆生成全天总结，只返回 JSON 对象：{"title":"标题","summary":"摘要","points":["当天主题"]}。不编造事实。'));}
  const configured=()=>$('conversationEndpoint').value.trim()&&$('conversationModel').value.trim()&&!$('conversationKey').value;
  function schedule(force=false){if(force)failed.clear();scheduled=true;if(timer)clearTimeout(timer);timer=setTimeout(()=>{timer=null;run();},300);}
  async function summarizeReadyDays(){let failures=0;const groups=new Map();for(const item of recordings){const key=dayKey(item.created);if(!groups.has(key))groups.set(key,[]);groups.get(key).push(item);}for(const [key,group] of groups){if(!group.some(content)||group.some(x=>content(x)&&!valid(x))||daily(group)||failed.has('day:'+key+signature(group)))continue;$('memoryStatus').textContent=`正在自动整理 ${dayLabel(group[0].created)} 的全天总结…`;const source=signature(group);try{const text=entries(group).reverse().filter(e=>e.topic).map(e=>`${time(e.created)} ${e.topic.title}：${e.topic.summary} ${e.topic.points.join('；')}`).join('\n'),data=await summarize(text);dailyCache.set(key,{source,data});try{localStorage.setItem('fourhz-memory-day-'+key,JSON.stringify({source,data}));}catch(_){}window.renderMemories(recordings);}catch(_){failed.add('day:'+key+source);failures++;}}return failures;}
  async function run(){if(busy)return;scheduled=false;if(!configured()){$('memoryStatus').textContent='请在「设置 → 服务与密钥 → 大模型」中配置模型，之后将自动整理。远程模型会接收转写文字。';return;}busy=true;$('memoryGenerate').disabled=true;let errors=0,lastError='';
    try{recordings=await memoryRecords();errors+=await summarizeReadyDays();const targets=recordings.filter(x=>content(x)&&!pending(x)&&!valid(x)&&!failed.has(x.id+'\0'+content(x))).sort((a,b)=>content(a).length-content(b).length);let n=0;for(const item of targets){$('memoryStatus').textContent=`正在自动整理记忆 ${++n}/${targets.length}…`;const source=content(item);try{const topics=await splitTopics(item);await saveDerived(item,source,{memoryTopics:{version:1,source,topics}});recordings=await memoryRecords();window.renderMemories(recordings);scheduleMaps();errors+=await summarizeReadyDays();}catch(error){failed.add(item.id+'\0'+source);errors++;lastError=String(error?.message||'未知错误').slice(0,140);}}
      recordings=await memoryRecords();errors+=await summarizeReadyDays();
      window.renderMemories(recordings);scheduleMaps();$('memoryGenerate').hidden=!(errors||failed.size);$('memoryStatus').textContent=(errors||failed.size)?`部分记忆暂未整理成功${lastError?'：'+lastError:''}，系统会自动重试。`:'记忆会在转写完成后自动整理。摘要可结合原声核对。';
    }catch(_){$('memoryStatus').textContent='无法读取记忆，请重试。';}finally{busy=false;$('memoryGenerate').disabled=false;if(scheduled)schedule();}
  }
  $('memoryGenerate').onclick=()=>schedule(true);window.scheduleMemoryRefresh=schedule;
  try{for(let i=0;i<localStorage.length;i++){const key=localStorage.key(i);if(key?.startsWith('fourhz-memory-day-')){try{dailyCache.set(key.slice(18),JSON.parse(localStorage.getItem(key)));}catch(_){}}}}catch(_){}
  memoryReady.then(()=>render()).catch(()=>{$('memoryStatus').textContent='无法打开记忆存储，请检查本机存储权限。';});
  schedule();scheduleMaps(1000);
  setInterval(()=>{if(failed.size)schedule(true);else if(!configured())schedule();},60000);
})();
