'use strict';
(() => {
  const panel=document.getElementById('liveSummary'),content=document.getElementById('liveSummaryText'),status=document.getElementById('liveSummaryStatus');
  let active=false,version=0,latest='',used='',cursor=0,summary=null,timer=null,controller=null,lastRequest=0;
  const question=`你是会议记录编辑，面向用户整理有用的信息，不是逐句复述转写。
按主题合并重复内容，优先保留结论、明确进展、待办和真正需要解决的问题。不按人名逐人罗列，不把录音测试、数数、语气词、重复寒暄、半句话、孤立词语或无意义错字写进总结，不猜测“手字”“结了”等碎片的含义。不写“转写内容混杂”“其他发言归属未确认”等质量分析。
只有原文明确支持时才出现姓名（例如负责人或有分歧的观点）；不要输出任何“（已确认）”“（未确认）”“（归属待核验）”内部标记。归属待核验的材料不得当作确认事实，可总结内容但不标人名。疑问不能改成结论，保留条件、否定与不确定性；没有决定就不编造决定，没有负责人或日期就不补。
根据已有总结和新增内容更新，删除无意义的旧要点，保留仍然有效的信息。没有新增有效内容时保留有效总结；全部只是测试和零碎话时 sufficient=false，不凑要点。
只输出 JSON：{"sufficient":true,"title":"12字以内的具体主题","overview":"一句简短概述，不重复下方要点","points":[{"kind":"进展/结论/待办/待确认之一","text":"一条完整短句，尽量45字以内","evidence":"从本次提供的转写逐字引用的依据；沿用旧要点时可引用旧依据"}]}。最多4条，不必凑齐类别，不输出 Markdown。`;
  // 英文界面用英文提示词，要求英文总结；解析两种语言的结果都认（要点类别统一成中文键，显示时再翻译）。
  const questionEn='You are a meeting notes editor. Turn the transcript into useful notes for the user, not a line-by-line retelling. Write the summary in English, even if the transcript is in another language.\nMerge repeated content by topic. Keep decisions, clear progress, action items and open questions that really need resolving. Do not list people one by one. Leave out mic checks, counting, filler words, repeated greetings, half sentences, isolated words and meaningless typos, and do not guess what such fragments mean. Do not comment on transcript quality or speaker attribution.\nUse a name only when the transcript clearly supports it (for example an owner or a differing opinion). Never output internal tags such as "(confirmed)", "(unconfirmed)" or "(attribution pending)". Material with uncertain attribution must not be stated as confirmed fact; you may summarize it without names. Do not turn questions into decisions; keep conditions, negations and uncertainty. If nothing was decided, do not invent a decision; do not add owners or dates that were not said.\nUpdate from the previous summary and the new content: drop old points that no longer matter and keep what is still valid. If nothing useful was added, keep the valid summary. If everything is only testing and fragments, set sufficient=false instead of padding.\nOutput JSON only: {"sufficient":true,"title":"a specific topic, at most 6 words","overview":"one short sentence that does not repeat the points","points":[{"kind":"one of progress/decision/to-do/open question","text":"one complete short sentence, ideally under 25 words","evidence":"a verbatim quote from the transcript provided this time, in its original language; for a point kept from before you may quote its old evidence"}]}. At most 4 points; you do not need every kind. No Markdown.';
  const KINDS={'进展':'进展','结论':'结论','待办':'待办','待确认':'待确认',progress:'进展',decision:'结论',conclusion:'结论','to-do':'待办',todo:'待办','action item':'待办','open question':'待确认','to confirm':'待确认'};
  const clean=text=>String(text||'').replace(/[（(](?:已确认|未确认|归属待核验|归属未确认|confirmed|unconfirmed|attribution pending|attribution unconfirmed)[）)]/gi,'').replace(/\*\*/g,'').trim();
  function present(){
    content.replaceChildren();
    if(!summary?.sufficient){const empty=document.createElement('p');empty.className='summary-empty';empty.textContent=t('还没有足够的有效内容，继续交流后会自动整理。');content.append(empty);return;}
    if(summary.title){const title=document.createElement('h3');title.className='summary-topic';title.textContent=summary.title;content.append(title);}
    const intro=document.createElement('p');intro.className='summary-overview';intro.textContent=summary.overview;content.append(intro);
    const list=document.createElement('div');list.className='summary-points';
    for(const point of summary.items){const row=document.createElement('section'),label=document.createElement('span'),text=document.createElement('p');row.className='summary-point';label.className='summary-kind';label.textContent=t(point.kind);text.textContent=point.text;row.append(label,text);list.append(row);}content.append(list);
  }

  function stop(){active=false;version++;clearTimeout(timer);timer=null;controller?.abort();controller=null;panel.hidden=true;latest='';used='';cursor=0;summary=null;lastRequest=0;content.replaceChildren();status.textContent='';}
  function start(){stop();active=true;status.textContent=t('等待更多转写内容');}
  function schedule(delay){if(timer||!active)return;timer=setTimeout(()=>{timer=null;run();},delay);}
  function update(parts){
    if(!active)return;
    const source=parts.filter(part=>part.final&&part.text?.trim())
      .map(part=>part.text.trim()).join('\n');
    if(!source.startsWith(latest))cursor=0;
    latest=source;
    if(latest&&latest!==used)schedule(lastRequest?Math.max(0,25000-(Date.now()-lastRequest)):750);
  }
  async function run(){if(!active||controller||!latest||latest===used)return;const endpoint=document.getElementById('conversationEndpoint').value.trim(),model=document.getElementById('conversationModel').value.trim();
    if(!endpoint||!model){status.textContent=t('请先在「我的 → 服务与密钥 → 大模型」配置');return;}
    const source=latest,begin=cursor>source.length?0:Math.max(0,cursor-100),end=Math.min(source.length,begin+2000),input=source.slice(begin,end),token=version;lastRequest=Date.now();controller=new AbortController();const request=controller,timeout=setTimeout(()=>request.abort(),45000);status.textContent=summary?t('更新中…'):t('正在总结…');
    try{const excerpts=[];if(summary)excerpts.push({source:I18N.en?'Summary so far':'截至上次的总结',text:JSON.stringify(summary).slice(0,2400)});excerpts.push({source:I18N.en?'Recording transcript':'录音转写',text:input});const response=await fetch('/api/conversation-answer',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({endpoint,model,question:I18N.en?questionEn:question,history:[],excerpts}),signal:request.signal});if(!response.ok)throw Error('unavailable');const data=await response.json(),raw=String(data.text||'').trim().replace(/```(?:json)?/gi,''),match=raw.match(/\{[\s\S]*\}/);const result=JSON.parse(match?match[0]:raw);if(typeof result.overview!=='string'&&result.sufficient!==false||!Array.isArray(result.points))throw Error('invalid summary');if(token!==version||!active)return;
      const evidenceText=source+'\n'+JSON.stringify(summary||{}),items=[];
      for(const point of result.points.slice(0,4)){const legacy=typeof point==='string',text=clean(legacy?point:point?.text),evidence=legacy?'':String(point?.evidence||'').trim();if(!text||(!legacy&&(!evidence||!evidenceText.includes(evidence))))continue;items.push({kind:KINDS[String(point?.kind||'').trim().toLowerCase()]||'要点',text:text.slice(0,160),evidence});}
      summary={sufficient:result.sufficient!==false,title:clean(result.title).slice(0,40),overview:clean(result.overview).slice(0,180),items,points:items.map(p=>p.text)};present();cursor=end;used=end>=source.length?source:'';status.textContent=end<source.length?t('整理中…'):summary.sufficient?t('更新于 {time}',{time:new Date().toLocaleTimeString('zh-CN',{hour:'2-digit',minute:'2-digit',hour12:false})}):t('等待有效内容');}
    catch(e){if(token!==version||!active)return;status.textContent=summary?t('暂时无法更新，稍后重试'):t('暂时无法生成，请检查大模型设置');}
    finally{clearTimeout(timeout);if(controller===request)controller=null;if(active&&token===version&&latest!==used)schedule(25000);}
  }
  window.liveSummary={start,update,stop};
})();
