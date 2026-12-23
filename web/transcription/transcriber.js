'use strict';
// 界面文字用 core/i18n.js 的 t()；脱离页面运行（node 测试）时没有 t，原样返回中文。
if(typeof globalThis.t!=='function')globalThis.t=(zh,vars)=>vars?String(zh).replace(/\{(\w+)\}/g,(all,k)=>k in vars?String(vars[k]):all):zh;
// 还没起名的说话人用一组意象名代替「说话人 1」：按编号依次取，首字各不相同，名单、分栏里一眼分得清。
// 超过一轮后带序号（青竹 2）。编号不是数字的（旧录音里的标签）仍写「说话人 X」。
const SPEAKER_NAMES=['青竹','远山','晚风','白鹭','星河','流云','春水','松涛','明月','海棠','山岚','秋叶','细雨','清泉','暮雪','晨曦','长风','落霞','听澜','望舒'];
// 英文界面显示的意象名，和上面一一对应。名字只在显示时按编号算出，录音里存的是编号，不存这些名字。
const SPEAKER_NAMES_EN=['Bamboo','Mountain','Breeze','Egret','Galaxy','Cloud','Stream','Pine','Moon','Begonia','Mist','Maple','Drizzle','Spring','Snow','Dawn','Gale','Sunset','Tide','Luna'];
// 设置 → 显示「还没起名的人用意象名」，默认开。
let poeticSpeakerNames=true;
try{poeticSpeakerNames=localStorage.getItem('fourhz-poetic-speaker-names')!=='false';}catch{}
function speakerLabelIn(value,en) {
  const label=String(value || '').trim();
  const unknown=label.match(/^UNKNOWN(?:\s*#\s*|\s*[_-]\s*|\s+)?(\d+)?$/i);
  const numbered=label.match(/^SPEAKER[_-](\d+)$/i);
  if(unknown)return en?`Unknown speaker${unknown[1] ? ' '+unknown[1] : ''}`:`未知说话人${unknown[1] ? ' '+unknown[1] : ''}`;
  const number=Number(numbered ? numbered[1] : label);
  const names=en?SPEAKER_NAMES_EN:SPEAKER_NAMES;
  if(poeticSpeakerNames&&Number.isInteger(number)&&number>=1){const round=Math.floor((number-1)/names.length);return names[(number-1)%names.length]+(round?` ${round+1}`:'');}
  return en?`Speaker ${numbered ? numbered[1] : label}`:`说话人 ${numbered ? numbered[1] : label}`;
}
// 显示用：跟随界面语言。
function formatSpeakerLabel(value){return speakerLabelIn(value,typeof I18N!=='undefined'&&I18N.en===true);}
// 存进录音的转写文字用：始终是中文叫法，和以前存下的一致。
function storedSpeakerLabel(value){return speakerLabelIn(value,false);}
// 是不是还没起名时的默认叫法（意象名、「说话人 X」或「待识别」，中英文界面的都算）：起名的逻辑据此判断要不要用别处的名字。
function isDefaultSpeakerName(name){
  const text=String(name||'').trim();
  return !text||/^(?:待识别|说话人[\s#_-]*\w*|未知说话人(?:\s*\d+)?)$/u.test(text)||new RegExp(`^(?:${SPEAKER_NAMES.join('|')})(?: \\d+)?$`,'u').test(text)
    ||/^(?:Speaker[\s#_-]*\w*|Unknown speaker(?:\s*\d+)?)$/i.test(text)||new RegExp(`^(?:${SPEAKER_NAMES_EN.join('|')})(?: \\d+)?$`).test(text);
}
// 转写器的公共部分：文字和状态回调。多人会议转写见 meeting-transcriber.js。
class Transcriber {
  constructor(onText, onStatus) { this.onText=onText; this.onStatus=onStatus; this.finished=false; }
}
