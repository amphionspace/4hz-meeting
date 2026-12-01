'use strict';
class AudioWave {
  constructor(stream, svg){
    this.stream=stream;this.svg=svg;this.levels=Array(64).fill(0);this.frame=0;this.stopped=false;
    this.paths=svg.querySelectorAll('path');
    this.page=svg.closest('#home');
    this.lastDraw=-Infinity;
  }
  async start(){
    try{this.ctx=new AudioContext();this.src=this.ctx.createMediaStreamSource(this.stream);this.analyser=this.ctx.createAnalyser();this.analyser.fftSize=2048;this.samples=new Float32Array(this.analyser.fftSize);this.src.connect(this.analyser);await this.ctx.resume();if(this.stopped)return;this.frame=requestAnimationFrame(time=>this.draw(time));}catch(e){await this.stop();}
  }
  draw(time){
    if(this.stopped)return;
    this.frame=requestAnimationFrame(next=>this.draw(next));
    if(this.page?.hidden || document.hidden || time-this.lastDraw<32)return;
    this.lastDraw=time;
    this.analyser.getFloatTimeDomainData(this.samples);let energy=0;for(const v of this.samples)energy+=v*v;
    this.levels.push(Math.min(1,Math.sqrt(energy/this.samples.length)*5));this.levels.shift();
    const build=(offset,scale)=>{let path='';for(let i=0;i<this.levels.length;i++){const x=i*960/(this.levels.length-1),y=28+Math.sin((i+offset)*.43)*this.levels[i]*14*scale;path+=`${i?' L':'M'}${x.toFixed(1)} ${y.toFixed(1)}`;}return path;};
    this.paths[0].setAttribute('d',build(8,.55));this.paths[1].setAttribute('d',build(14,.35));this.paths[2].setAttribute('d',build(0,1));
  }
  async stop(){this.stopped=true;cancelAnimationFrame(this.frame);if(this.src)this.src.disconnect();if(this.ctx && this.ctx.state!=='closed')await this.ctx.close();}
}
