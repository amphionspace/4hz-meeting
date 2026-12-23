'use strict';
// 音频质量检查：只查服务端看不到或来不及看的问题。只看几项信号指标（底噪、说话电平、削波、高频），不判断“好不好听”。
// - 单段音频（登记声纹、手动添加人物）上传前检查：这两条路服务端不看内容。
// - 会议实时流只查采集设备的问题（没声音、爆音、高频被截掉）；会中某人的话为什么攒不成注册音频（太吵、太短、和别人重叠），
//   由服务端在 segment.turns[].note 里给出（meeting-transcriber.js）。
// 阈值用本机已存的会议录音、服务端切出的注册音频，以及把它们人为加噪、削波后的版本定的：好音频都不触发，加噪到信噪比约 5 dB、
// 放大 4 倍削波、10 秒无声、走了系统通话处理的录音都会触发。
(()=>{
  const FRAME=320; // 16 kHz 下 20 毫秒
  const db=p=>10*Math.log10(Math.max(p,1e-12));
  const pct=(values,q)=>{if(!values.length)return -120;const s=Float64Array.from(values).sort();return s[Math.min(s.length-1,Math.floor(q*s.length))];};
  // 底噪取最安静的 5% 帧，说话电平取最响的 10% 帧；嘈杂 = 底噪本身不低（安静房间里没人说话不算）且说话只比底噪高一点。
  const NOISY_FLOOR=-55,LOW_SNR=12;
  const noisy=s=>s.floor>NOISY_FLOOR&&s.snr<LOW_SNR;
  // samples：16 kHz、-1～1 的 Float32Array（单段音频解码后）
  function analyze(samples){
    const p=[];let clipped=0;
    for(let i=0;i+FRAME<=samples.length;i+=FRAME){let e=0;for(let k=i;k<i+FRAME;k++){const x=samples[k];e+=x*x;if(x>=0.999||x<=-0.999)clipped++;}p.push(db(e/FRAME));}
    const floor=pct(p,.05),speech=pct(p,.9);
    return {floor,speech,snr:speech-floor,speechSeconds:p.filter(v=>v>Math.max(floor+10,-60)).length*FRAME/16000,clipped:samples.length?clipped/samples.length:0};
  }
  // 单段音频（登记声纹、手动添加人物）：听不出说话声才拦下；噪声大、爆音只提示，照常登记。
  function review(stats,minSpeech=1.5){
    if(stats.speechSeconds<minSpeech)return {block:noisy(stats)?t('背景噪声太大，说话声几乎被盖住了，请到安静的地方重新录一段。'):t('没有听到足够的说话声（不到 {n} 秒），请靠近麦克风重新录一段，或换一段单人语音。',{n:minSpeech})};
    if(noisy(stats))return {hint:t('背景噪声较大，识别这个人可能不准；建议到安静的地方重录一段。')};
    if(stats.clipped>0.001)return {hint:t('声音过大出现了爆音，建议离麦克风远一点重录一段。')};
    return {};
  }
  // 会议实时流：每 100 毫秒喂一帧 16 kHz s16le PCM。只提醒不拦截（丢帧会让服务端的时间轴错位）；每种问题一场会议只提醒一次。
  class LiveQuality{
    constructor(onWarn){this.onWarn=onWarn;this.clipSeconds=[];this.clipped=0;this.silent=0;this.frames=0;this.said=new Set();this.band={hi:0,lo:0,ticks:0,floor:null,windows:[]};}
    warn(reason,text){if(this.said.has(reason))return;this.said.add(reason);this.onWarn(text,reason);}
    push(buffer){
      const x=new Int16Array(buffer);
      for(let i=0;i+FRAME<=x.length;i+=FRAME){let e=0;for(let k=i;k<i+FRAME;k++){const v=x[k]/32768;e+=v*v;if(x[k]>=32767||x[k]<=-32768)this.clipped++;}this.silent=db(e/FRAME)<-90?this.silent+1:0;}
      if(++this.frames%10)return; // 每秒评估一次
      this.clipSeconds.push(this.clipped);this.clipped=0;if(this.clipSeconds.length>10)this.clipSeconds.shift();
      if(this.silent>=500)this.warn('silent',t('已经 10 秒没有收到麦克风的声音，请检查麦克风是否被静音或拔掉；没有声音就没法认出说话的人。'));
      if(this.clipSeconds.filter(n=>n>=32).length>=3)this.warn('clipping',t('声音过大出现了爆音，请离麦克风远一点，或在系统设置里调低输入音量。'));
    }
    // 原生采样率下 8–12 kHz 的能量：系统通话处理和蓝牙耳机的通话模式都会把它截掉（词间也常被压成静音）。
    // low/high：同一时刻 300–4000 Hz 与 8–12 kHz 的功率（线性）。只统计有人说话的时刻，每 5 秒说话算一个比值，取前 6 个的中位数判断一次。
    spectrum(low,high){
      const b=this.band,l=db(low);
      b.floor=b.floor===null?l:Math.min(l,b.floor+0.05);
      if(l<b.floor+15||b.windows.length>=6)return;
      b.lo+=low;b.hi+=high;if(++b.ticks<20)return;
      b.windows.push(db(b.hi)-db(b.lo));b.lo=b.hi=b.ticks=0;
      if(b.windows.length<6)return;
      const s=[...b.windows].sort((x,y)=>x-y);
      if((s[2]+s[3])/2<-30)this.warn('band',t('录音的高频被截掉了，像是经过了系统的通话处理或蓝牙耳机的通话模式，自动注册的声音会变差；用蓝牙耳机的话请改用电脑或外接麦克风。'));
    }
    // 在会议的 AudioContext 上挂一个频谱分析，每 250 毫秒取一次；原生采样率太低（看不到 8 kHz 以上）时不检查。返回停止函数。
    listen(context,source){
      if(context.sampleRate<24000)return ()=>{};
      const analyser=context.createAnalyser();analyser.fftSize=2048;analyser.smoothingTimeConstant=0;source.connect(analyser);
      const bins=new Float32Array(analyser.frequencyBinCount),hz=context.sampleRate/analyser.fftSize;
      const sum=(from,to)=>{let p=0;for(let k=Math.ceil(from/hz);k<Math.min(bins.length,to/hz);k++)p+=10**(bins[k]/10);return p;};
      const timer=setInterval(()=>{analyser.getFloatFrequencyData(bins);this.spectrum(sum(300,4000),sum(8000,12000));},250);
      return ()=>{clearInterval(timer);try{source.disconnect(analyser);}catch(e){}};
    }
  }
  window.audioQuality={analyze,review,LiveQuality};
})();
