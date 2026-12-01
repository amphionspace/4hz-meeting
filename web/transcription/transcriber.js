'use strict';
// 还没起名的说话人用一组意象名代替「说话人 1」：按编号依次取，首字各不相同，名单、分栏里一眼分得清。
// 超过一轮后带序号（青竹 2）。编号不是数字的（旧录音里的标签）仍写「说话人 X」。
const SPEAKER_NAMES=['青竹','远山','晚风','白鹭','星河','流云','春水','松涛','明月','海棠','山岚','秋叶','细雨','清泉','暮雪','晨曦','长风','落霞','听澜','望舒'];
// 设置 → 显示「还没起名的人用意象名」，默认开。
let poeticSpeakerNames=true;
try{poeticSpeakerNames=localStorage.getItem('fourhz-poetic-speaker-names')!=='false';}catch{}
function formatSpeakerLabel(value) {
  const label=String(value || '').trim();
  const unknown=label.match(/^UNKNOWN(?:\s*#\s*|\s*[_-]\s*|\s+)?(\d+)?$/i);
  const numbered=label.match(/^SPEAKER[_-](\d+)$/i);
  if(unknown)return `未知说话人${unknown[1] ? ' '+unknown[1] : ''}`;
  const number=Number(numbered ? numbered[1] : label);
  if(poeticSpeakerNames&&Number.isInteger(number)&&number>=1){const round=Math.floor((number-1)/SPEAKER_NAMES.length);return SPEAKER_NAMES[(number-1)%SPEAKER_NAMES.length]+(round?` ${round+1}`:'');}
  return `说话人 ${numbered ? numbered[1] : label}`;
}
// 是不是还没起名时的默认叫法（意象名、「说话人 X」或「待识别」）：认人、起名的逻辑据此判断要不要用别处的名字。
function isDefaultSpeakerName(name){
  const text=String(name||'').trim();
  return !text||/^(?:待识别|说话人[\s#_-]*\w*|未知说话人(?:\s*\d+)?)$/u.test(text)||new RegExp(`^(?:${SPEAKER_NAMES.join('|')})(?: \\d+)?$`,'u').test(text);
}
// 转写器的公共部分：文字和状态回调。多人会议转写见 meeting-transcriber.js。
class Transcriber {
  constructor(onText, onStatus) { this.onText=onText; this.onStatus=onStatus; this.finished=false; }
}
