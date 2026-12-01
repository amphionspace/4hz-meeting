'use strict';
// 把识别结果逐字放出。伪流式服务每隔几秒才返回一大段，若总在固定的几百毫秒内放完，就是一下涌出再长时间停住。
// 这里按近来每秒收到多少字（speed）放出新字：略快于来字的速度，不慢于每秒 rate 字，放完一批的时长限制在 base–cap 毫秒之间。
// cap 即最多滞后多久；还不知道来字速度时按每秒 rate 的两倍放，小批仍在 base 内放完，大段不一下涌出。
// reply 是助手回答用的：回答有尽头，模型说完就该跟着说完，所以几乎不刻意滞后（最多 cap 400 毫秒）。
// realtime 是默认模式：多人会议一段话说完要等约 1.2 秒才出结果，显示上不再多拖，一批最多 0.7 秒放完、每秒至少 40 字。
const FLOW_MODES={realtime:{base:120,cap:700,rate:40},continuous:{base:580,cap:5000,rate:6},classic:{base:200,cap:3000,rate:12},reply:{base:120,cap:400,rate:60}};
class TextFlow {
  constructor(onChange, options={}){
    this.onChange=onChange;this.mode=options.mode||'realtime';this.interval=options.interval||20;
    this.clock=options.clock||(()=>performance.now());this.next=options.next||(callback=>requestAnimationFrame(callback));this.cancel=options.cancel||(id=>cancelAnimationFrame(id));this.visible=options.visible||(()=>!document.hidden);
    this.rows=new Map();this.order=[];this.frame=null;this.last=0;this.speed=null;this.arrival=null;this.received=0;this.segmenter=typeof Intl.Segmenter==='function'?new Intl.Segmenter(undefined,{granularity:'grapheme'}):null;
  }
  window(remaining,speed=this.speed){
    const {base,cap,rate}=FLOW_MODES[this.mode]||FLOW_MODES.realtime;
    return Math.min(cap,Math.max(base,remaining/(speed===null?rate*2:Math.max(rate,speed*1.25))*1000));
  }
  setMode(mode){if(!FLOW_MODES[mode])return;this.mode=mode;const now=this.clock();for(const row of this.rows.values())if(row.shown<row.chars.length)row.deadline=now+this.window(row.chars.length-row.shown);}
  setInterval(ms){if(Number.isInteger(ms)&&ms>=20&&ms<=2000)this.interval=ms;}
  segment(value){return [...this.segmenter.segment(value)].map(item=>item.segment);}
  // 流式追加时复用已切好的字素，只切新增的部分：否则每来一段增量都要把全文重切一遍。
  // 末尾那个字素连同新字符一起重切，因为组合符或 emoji 序列可能跨两次增量才合成一个字素。
  split(value,row){
    if(!this.segmenter)return Array.from(value);
    if(row && row.value && row.chars.length && value.length>row.value.length && value.startsWith(row.value)){
      const kept=row.chars.slice(0,-1),from=row.value.length-row.chars[row.chars.length-1].length;
      return kept.concat(this.segment(value.slice(from)));
    }
    return this.segment(value);
  }
  update(segments){
    const now=this.clock(),seen=new Set(),wasMoving=[...this.rows.values()].some(row=>row.shown<row.chars.length),started=[];this.order=[];
    // 同一句换了 id（如多人会议里临时结果换成按人转写）时，新行接着被替换行已显示的字数，不整句消失再从头打。
    const incoming=new Set(segments.map(part=>String(part.id)));let carry=0,added=0;
    for(const [key,row] of this.rows)if(!incoming.has(key))carry+=row.shown;
    for(const part of segments){
      const key=String(part.id);if(seen.has(key))continue;seen.add(key);this.order.push(key);
      const value=part.text||'';let row=this.rows.get(key);
      if(row && row.value===value){row.part=part;if(!this.visible())row.shown=row.chars.length;continue;}
      const chars=this.split(value,row);
      if(!row){const inherit=Math.min(carry,chars.length);carry-=inherit;row={chars:chars.slice(0,inherit),shown:inherit,pos:inherit,deadline:now};this.rows.set(key,row);}
      const oldLength=row.chars.length,wasPending=row.shown<oldLength;
      // 已显示部分的修订原地换字，显示的字数不变。
      row.value=value;row.chars=chars;row.part=part;row.shown=Math.min(row.shown,chars.length);
      if(!this.visible())row.shown=chars.length;
      if(chars.length>oldLength)added+=chars.length-oldLength;
      if(row.shown>=chars.length)row.pos=row.shown;
      else if(!wasPending){row.pos=row.shown+1;started.push(row);}
      else{row.pos=Math.min(Math.max(row.pos,row.shown),row.shown+1);if(chars.length>oldLength)started.push(row);}
    }
    for(const key of this.rows.keys())if(!seen.has(key))this.rows.delete(key);
    // 只按新增的字估计来字速度；40 毫秒内连发的事件合成一批，改名等不改文字的更新不算。
    // 这一批按到达前的速度放出，免得一大段把自己的放出速度也带快（第一次估计时用本次的）。
    let speed=this.speed;
    if(added){if(this.arrival===null){this.arrival=now;}else{this.received+=added;if(now-this.arrival>=40){const sample=this.received/Math.min(now-this.arrival,10000)*1000;speed=this.speed??sample;this.speed=this.speed===null?sample:this.speed*0.7+sample*0.3;this.arrival=now;this.received=0;}}}
    for(const row of started)row.deadline=now+this.window(row.chars.length-row.shown,speed);
    if(!wasMoving)this.last=now;this.emit();this.schedule();
  }
  emit(){this.onChange(this.order.map(key=>{const row=this.rows.get(key);return {...row.part,text:row.chars.slice(0,row.shown).join('')};}));}
  schedule(){if(this.frame!==null || ![...this.rows.values()].some(row=>row.shown<row.chars.length))return;this.frame=this.next(()=>this.tick());}
  tick(){
    this.frame=null;const now=this.clock(),elapsed=this.last?now-this.last:this.interval;
    if(elapsed<this.interval){this.schedule();return;}
    this.last=now;let moved=false;
    for(const row of this.rows.values()){
      const total=row.chars.length;if(row.shown>=total)continue;
      // 按到截止时间的剩余时长匀速推进，不足一字的进度留到下一帧；新一批的第一个字在首帧就出现。
      row.pos=!this.visible() || now>=row.deadline?total:Math.min(total,row.pos+(total-row.pos)*elapsed/(row.deadline-now+elapsed));
      const shown=Math.floor(row.pos);if(shown>row.shown){row.shown=shown;moved=true;}
    }
    if(moved)this.emit();this.schedule();
  }
  clear(){if(this.frame!==null)this.cancel(this.frame);this.frame=null;this.rows.clear();this.order=[];this.last=0;this.speed=null;this.arrival=null;this.received=0;}
}
if(typeof module!=='undefined')module.exports={TextFlow};
