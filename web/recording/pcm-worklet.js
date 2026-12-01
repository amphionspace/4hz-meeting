class PcmCapture extends AudioWorkletProcessor {
  constructor() {
    super(); this.position = 0; this.samples = []; this.frame = [];
    // Anti-aliasing low-pass (windowed sinc, cutoff 7 kHz) before going down to 16 kHz: interpolating the raw stream folds
    // everything above 8 kHz back into the speech band, which is what the service cuts enrollment audio from.
    const n = Math.round(sampleRate / 16000 * 48) | 1, fc = 7000 / sampleRate, taps = [];
    for (let k = 0; k < n; k++) {
      const x = k - (n - 1) / 2, w = 0.42 - 0.5 * Math.cos(2 * Math.PI * k / (n - 1)) + 0.08 * Math.cos(4 * Math.PI * k / (n - 1));
      taps.push((x === 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x)) * w);
    }
    const sum = taps.reduce((a, b) => a + b, 0);
    this.taps = Float64Array.from(taps, t => t / sum); this.history = new Float64Array(n); this.head = 0;
    this.port.onmessage = e => { if(e.data==='flush') { this.send(); this.port.postMessage('flushed'); } };
  }
  send() { if (!this.frame.length) return; const buffer=new ArrayBuffer(this.frame.length*2), view=new DataView(buffer); this.frame.forEach((x,n)=>view.setInt16(n*2,x,true)); this.port.postMessage(buffer,[buffer]); this.frame=[]; }
  process(inputs) {
    const input = inputs[0]?.[0];
    if (!input) return true;
    const taps = this.taps, history = this.history, n = taps.length;
    for (const x of input) {
      history[this.head] = x;
      let y = 0;
      for (let k = 0, j = this.head; k < n; k++, j = j ? j - 1 : n - 1) y += taps[k] * history[j];
      this.head = (this.head + 1) % n;
      this.samples.push(y);
    }
    // Linear interpolation with a fractional cursor maintained across render blocks.
    const step = sampleRate / 16000;
    while (this.position + 1 < this.samples.length) {
      const i = Math.floor(this.position), f = this.position - i;
      const value = Math.max(-1, Math.min(1, this.samples[i] * (1-f) + this.samples[i+1] * f));
      this.frame.push(value < 0 ? Math.round(value * 32768) : Math.round(value * 32767));
      this.position += step;
      if (this.frame.length === 1600) {
        this.send();
      }
    }
    const consumed = Math.floor(this.position);
    this.samples.splice(0, consumed); this.position -= consumed;
    return true;
  }
}
registerProcessor('pcm-capture', PcmCapture);
