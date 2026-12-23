'use strict';
// 录音麦克风守护：录音中每秒看一眼麦克风这一路，出问题自动接回，接不回就常驻提示，不让录音和转写悄悄停掉。
// 起因（2026-11-24 上午的录音）：录音用的是 USB 摄像头自带的麦克风，录音中打开这个摄像头，同一个 USB 设备上的麦克风会断几秒；
// 页面没有任何处理，录音和转写从那以后一直收不到声音，计时还在走、页面也不报错。
// 看四件事：麦克风轨道断了（ended）、被系统静音超过 3 秒（muted）、音频处理被系统暂停或打断（AudioContext 不在 running，
// 或时钟不走）、连续 8 秒完全没有声音（数字静音，真实房间再安静也有底噪）。前三种自动接回；接回后仍完全无声就提示换麦克风。
// 暂停录音时不检查（暂停本来就停了音频处理）。
window.createMicGuard = ({mic, reconnect, paused, report, recovered}) => {
  let timer = null, analyser = null, attached = null, buffer = null;
  let mutedSince = 0, silentSince = 0, lastClock = -1, clockStuckSince = 0, busy = false, warned = false, attempts = 0;
  const now = () => performance.now();
  // 界面文字（tick 里的 t 是时间，所以另起个名字）。
  const say = (zh, vars) => window.t ? window.t(zh, vars) : zh;
  function attach(session) {
    if (attached === session.source) return;
    try {
      analyser ??= session.context.createAnalyser();
      analyser.fftSize = 2048;
      buffer = new Float32Array(analyser.fftSize);
      try { attached?.disconnect(analyser); } catch {}
      session.source.connect(analyser);
      attached = session.source;
    } catch { attached = null; }
  }
  function peak() {
    if (!analyser || !buffer) return null;
    analyser.getFloatTimeDomainData(buffer);
    let max = 0;
    for (const value of buffer) max = Math.max(max, Math.abs(value));
    return max;
  }
  async function fix(reason) {
    if (busy) return;
    busy = true;
    attempts++;
    try {
      report(say('{reason}，正在重新接上麦克风；录音时间不会中断。', {reason: say(reason)}), false);
      const ok = await reconnect();
      mutedSince = silentSince = clockStuckSince = 0;
      if (ok) { warned = false; recovered?.(reason); report(say('麦克风已重新接上，录音和转写继续。'), false); }
      else report(say('麦克风接不上了：请检查麦克风是否插好，或在「麦克风」里换一个，然后继续录音。'), true);
    } finally { busy = false; }
  }
  async function tick() {
    const session = mic();
    if (!session || busy) return;
    if (paused()) { mutedSince = silentSince = clockStuckSince = 0; lastClock = -1; return; }
    const t = now(), context = session.context, track = session.input?.getAudioTracks?.()[0];
    // 音频处理被系统暂停 / 打断（WebKit 有 interrupted 状态）：先试着恢复，恢复不了再重接。
    if (context.state !== 'running') {
      try { await context.resume(); } catch {}
      if (context.state !== 'running') { await fix('录音的音频处理被系统打断了'); return; }
    }
    // 时钟不走：状态写着 running，其实已经不处理音频了。
    if (context.currentTime === lastClock) { clockStuckSince ||= t; if (t - clockStuckSince > 3000) { await fix('录音的音频处理停住了'); return; } }
    else { clockStuckSince = 0; lastClock = context.currentTime; }
    if (!track || track.readyState === 'ended') { await fix('麦克风断开了'); return; }
    if (track.muted) { mutedSince ||= t; if (t - mutedSince > 3000) { await fix('麦克风被系统静音了'); return; } }
    else mutedSince = 0;
    attach(session);
    const level = peak();
    if (level != null && level < 3e-5) {
      silentSince ||= t;
      if (t - silentSince > 8000) {
        // 先重接一次（多半是设备掉了）；接回后还是完全没声音，就常驻提示，不反复重接。
        if (attempts < 1) { await fix('麦克风几秒钟完全没有声音'); return; }
        if (!warned) { warned = true; report(say('麦克风一直没有声音：请检查麦克风是否插好、有没有被静音，或在「麦克风」里换一个。'), true); }
      }
    } else if (level != null) {
      silentSince = 0; attempts = 0;
      if (warned) { warned = false; report(say('麦克风有声音了，录音和转写继续。'), false); }
    }
  }
  return {
    start() { this.stop(); attempts = 0; warned = false; timer = setInterval(() => { tick().catch(() => {}); }, 1000); },
    stop() { clearInterval(timer); timer = null; try { attached?.disconnect(analyser); } catch {} attached = null; analyser = null; buffer = null; mutedSince = silentSince = clockStuckSince = 0; lastClock = -1; },
    check: () => tick(),
  };
};
