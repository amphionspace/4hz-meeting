'use strict';
// 用「服务与密钥 → 大模型」的模型从转写里认出说话人姓名，补会议服务认不出的情况：
// 服务端只认原文里逐字出现的「我叫/我是X」，口误纠正（「我是张山，哎读错了，是张三」）、人名被识别成近音字时认不出，
// 历史录音也没有服务端会话可用。这里让模型给出「编号 → 姓名 + 依据行」，再逐条核对依据确实在原文里，核对不过的丢掉。
// 优先级：手动改的名字 > 会议服务认出的名字 > 这里认出的名字；只给还没有名字的说话人补名字。
(function(root){
  // 英文会议的同类说法也算线索（只收「my name is / call me」这类明确的，免得太常触发）。
  const CUE=/我(?:是|叫|姓)|名字|叫我|喊我|读错|自我介绍|大家好|\bmy name(?:'s| is)\b|\bcall me\b|\bintroduce myself\b/i;
  const NOT_NAMES=new Set(['说话人','普通话','老师','同学','大家','同事','领导','老板','我们','你们','他们','自己','本人','这个','那个']);
  const NOT_NAMES_EN=new Set(['speaker','everyone','everybody','teacher','boss','team','guys','here','sorry','mandarin','english']);
  // 英文界面时发给模型的说明和资料用英文；界面语言不代表会议语言，所以核对模型回答时两种写法都认。
  const english=()=>root.I18N?.en===true;
  const tr=text=>typeof root.t==='function'?root.t(text):text;
  const MAX_CHARS=2400,MAX_EXCERPTS=12;
  const clean=text=>String(text||'').replace(/[\s，。、！？!?,.;；:："“”'‘’「」（）()\-—…·]/g,'');
  const validName=name=>typeof name==='string'&&(/^[一-龥·A-Za-z]{2,12}$/.test(name)||name.length<=24&&/^[A-Za-z][A-Za-z'’-]*(?: [A-Za-z][A-Za-z'’-]*){1,2}$/.test(name))
    &&!NOT_NAMES.has(name)&&!NOT_NAMES_EN.has(name.toLowerCase())&&!/^说话人/.test(name)&&!/^speaker\b/i.test(name);

  // 要看的行：行数少时全看；多时只看提到名字线索的行及前后几行（点名后接话、口误纠正都在附近）。
  function windowOf(lines,focus){
    const total=lines.reduce((n,l)=>n+l.text.length+12,0);
    if(!focus&&total<=MAX_CHARS*MAX_EXCERPTS)return lines;
    const keep=new Set(),hits=focus||lines.filter(l=>CUE.test(l.text)).map(l=>l.n);
    for(const n of hits)for(let k=n-4;k<=n+4;k++)keep.add(k);
    return lines.filter(l=>keep.has(l.n));
  }
  function excerpts(lines){
    const out=[];let text='',first=null,last=null;
    const en=english();
    const push=()=>{if(text)out.push({source:en?`Lines ${first}–${last}`:`第 ${first}–${last} 行`,text:text.trim()});text='';first=null;};
    for(const l of lines){const row=en?`[${l.n}] Speaker ${l.speaker}: ${l.text}\n`:`[${l.n}] 说话人${l.speaker}：${l.text}\n`;if(text&&text.length+row.length>MAX_CHARS)push();if(first==null)first=l.n;last=l.n;text+=row.slice(0,MAX_CHARS);}
    push();return out.slice(-MAX_EXCERPTS);
  }
  function question(targets){
    if(english())return ['The material is a speech-recognition transcript of a multi-speaker meeting. Each line has the format "[line number] Speaker N: text". The meeting may be in Chinese, English or another language. Names may be transcribed as words that sound the same or similar.',
      `Task: find the real names of these speakers who have no name yet: ${targets.map(n=>`Speaker ${n}`).join(', ')}.`,
      'Give a name only when one of these two kinds of evidence holds:',
      'self: the speaker introduces themselves on this line (e.g. "my name is", "I\'m", "call me", 我叫, 我是, 我姓, 我的名字是), so the speaker of this line is that person. If they correct a slip on the spot, use the corrected name (e.g. "I\'m Wang Hai, sorry, I mean Wang Kai" gives Wang Kai).',
      'addressed: someone else calls them by name on this line (the name opens the sentence or stands alone), and they reply within the next one or two lines.',
      'Do not give: names of third parties who are only mentioned; obvious joke names (e.g. "my name is Mandarin"); names the speaker says are casual, an example or for testing; cases where several different people seem to be talking under the same speaker number.',
      'Return only a JSON array, with no Markdown and no explanation: [{"speaker":"2","name":"the name","line":12,"heard":"the name exactly as it appears in the transcript (only the name, no other words)","basis":"self|addressed","confidence":0.9}]. Write name in the language and script used in the transcript. If nothing can be determined, return [].'].join('\n');
    return ['资料是多人会议的语音识别转写，每行格式「[行号] 说话人编号：原文」。人名可能被识别成同音或近音字。',
      `任务：为这些还没有名字的说话人找出真实姓名：${targets.map(t=>`说话人${t}`).join('、')}。`,
      '只在下面两种依据成立时给出：',
      'self：本人在这一行自我介绍（我叫、我是、我姓、我的名字是），这一行的说话人就是他；本人当场纠正口误时取纠正后的名字（例：「我是王海，哎说错了，是王凯」取王凯）。',
      'addressed：别人在这一行点名叫他（名字在句首或单独成句），紧接着的一两行由他接话。',
      '不要给：只是提到第三人；明显开玩笑的名字（如「我叫普通话」）；本人表示是随口说、举例或测试用的名字；同一编号的话里出现了几个不同的人在说话、分不清是谁。',
      '只返回 JSON 数组，不要 Markdown、不要解释：[{"speaker":"2","name":"姓名","line":12,"heard":"原文里实际出现的名字本身（只写名字，不带其他字）","basis":"self|addressed","confidence":0.9}]。没有可确定的就返回 []。'].join('\n');
  }
  // 逐条核对模型的回答：编号要在待认列表里，依据行要存在，heard 要逐字出现在那一行，self 的依据行要是他本人说的，
  // addressed 要在之后两行内由他接话；同一人取把握最大的一条，同一个名字不给两个人。
  function check(answer,lines,targets,min=0.7){
    if(!Array.isArray(answer))return [];
    const byLine=new Map(lines.map(l=>[l.n,l])),want=new Set(targets.map(String)),best=new Map();
    for(const x of answer){
      if(!x||typeof x!=='object')continue;
      const speaker=String(x.speaker??'').replace(/^(?:说话人|speaker)\s*/i,''),name=String(x.name||'').trim(),heard=String(x.heard||'').trim();
      const line=byLine.get(Number(x.line)),basis=x.basis,confidence=Number(x.confidence);
      if(!want.has(speaker)||!validName(name)||!line||!heard||!(confidence>=min))continue;
      if(!clean(line.text).includes(clean(heard)))continue;
      if(basis==='self'){if(line.speaker!==speaker||!clean(line.text).includes(clean(name)))continue;}
      else if(basis==='addressed'){if(line.speaker===speaker||!clean(line.text).includes(clean(name))||![1,2].some(k=>byLine.get(line.n+k)?.speaker===speaker))continue;}
      else continue;
      const prior=best.get(speaker);if(!prior||confidence>prior.confidence)best.set(speaker,{speaker,name,heard,basis,confidence,line:line.n,evidence:line.text});
    }
    const byName=new Map();
    for(const p of best.values()){const prior=byName.get(p.name);if(!prior||p.confidence>prior.confidence)byName.set(p.name,p);}
    return [...byName.values()].sort((a,b)=>a.line-b.line);
  }
  function parse(text){
    const raw=String(text||'').replace(/```(?:json)?/gi,'').trim();
    try{return JSON.parse(raw);}catch(_){const m=raw.match(/\[[\s\S]*\]/);if(!m)throw new Error(tr('模型返回格式不正确'));return JSON.parse(m[0]);}
  }
  function settings(){
    const doc=root.document;if(!doc)return null;
    const endpoint=doc.getElementById('conversationEndpoint')?.value.trim()||'',model=doc.getElementById('conversationModel')?.value.trim()||'';
    return endpoint&&model?{endpoint,model}:null;
  }
  async function ask(payload,signal){
    const response=await fetch('/api/conversation-answer',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload),signal});
    if(!response.ok)throw new Error(tr('大模型服务不可用'));
    return (await response.json()).text;
  }
  // lines：[{n, speaker, text}]，n 从 1 起；targets：待认的编号；focus：只看这几行附近（实时会议用）。
  async function find(lines,{targets,focus=null,min=0.7,request=ask,config=settings(),timeout=90000}={}){
    if(!config||!targets?.length||!lines.length)return [];
    const picked=windowOf(lines,focus);if(!picked.length)return [];
    const controller=typeof AbortController!=='undefined'?new AbortController():null,timer=controller?setTimeout(()=>controller.abort(),timeout):null;
    try{
      const text=await request({endpoint:config.endpoint,model:config.model,task:'extract',question:question(targets),history:[],excerpts:excerpts(picked)},controller?.signal);
      return check(parse(text),lines,targets,min);
    }catch(e){if(e?.name==='AbortError')throw new Error(tr('大模型请求超时'));throw e;}
    finally{if(timer)clearTimeout(timer);}
  }
  const api={CUE,find,check,excerpts,windowOf,question,parse,settings,validName};
  root.nameFinder=api;
  if(typeof module!=='undefined'&&module.exports)module.exports=api;
})(typeof window!=='undefined'?window:globalThis);
