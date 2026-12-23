'use strict';
(() => {
  const el = id => document.getElementById(id);
  let session, context, stream, node, source, active = false, stopping = false, chain = Promise.resolve(), pending = 0;
  // readySeconds：注册门槛，取服务端 ready.reference_ready_seconds，不写死。
  let roster = [], rows = new Map(), enrollments = new Map(), memories = {}, urls = [], readySeconds = 0;
  async function request(action, extra = {}) {
    const response = await fetch('/api/speaker-stream', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({action, session, ...extra})});
    if (!response.ok) throw new Error(response.status === 503 ? t('请先保存 speaker-enroll 专用 API key。') : t('请求失败，请检查服务配置。'));
    return response.json();
  }
  function render() {
    urls.forEach(URL.revokeObjectURL); urls = [];
    el('speakers').replaceChildren();
    for (const speaker of roster) {
      const item = document.createElement('p');
      const collected = Number(speaker.progress || 0).toFixed(1);
      item.textContent = `${speaker.name || speaker.id} · ${speaker.enrolled ? t('已注册') : readySeconds ? t('已收集 {n} 秒 / {total} 秒', {n: collected, total: readySeconds}) : t('已收集 {n} 秒', {n: collected})}`;
      const enrollment = enrollments.get(speaker.id);
      if (enrollment?.audio) {
        const bytes = Uint8Array.from(atob(enrollment.audio), c => c.charCodeAt(0));
        const url = URL.createObjectURL(new Blob([bytes], {type:'audio/wav'})); urls.push(url);
        const player = document.createElement('audio'); player.controls = true; player.src = url;
        const link = document.createElement('a'); link.href = url; link.download = `${speaker.id}.wav`; link.textContent = t('下载注册音频'); item.append(player, link);
      }
      el('speakers').append(item);
    }
    el('transcripts').replaceChildren();
    for (const row of [...rows.values()].sort((a,b) => a.start - b.start)) {
      if (!row.text) continue;
      const p = document.createElement('p');
      const name = roster.find(s => s.id === row.speaker)?.name || row.speaker || t('未区分');
      const tag = row.partial ? t('（识别中）') : row.preliminary ? t('（初步）') : '';
      p.textContent = `${Number(row.start || 0).toFixed(1)}s · ${name}${tag}${t('：')}${row.text}`;
      el('transcripts').append(p);
    }
  }
  function receive(event) {
    const key = `${event.speaker}:${event.segment}`;
    if (event.type === 'ready') readySeconds = Number(event.reference_ready_seconds) || readySeconds;
    else if (event.type === 'speakers') {
      const removed = new Set(roster.filter(s => !event.speakers.some(n => n.id === s.id)).map(s => s.id));
      roster = event.speakers;
      for (const [id,row] of rows) if (removed.has(row.speaker)) rows.delete(id);
      for (const id of removed) { enrollments.delete(id); delete memories[id]; }
    } else if (event.type === 'enrollment') enrollments.set(event.speaker, event);
    else if (event.type === 'memory') memories[event.speaker] = event.memory;
    else if (event.type === 'segment') {
      (event.turns || []).forEach((turn,i) => {
        if (!rows.has(`${turn.speaker}:${event.segment}`)) rows.set(`pre:${event.segment}:${i}`, {...turn, segment:event.segment, preliminary:true});
      });
    } else if (event.type === 'transcript' || event.type === 'transcript_partial') {
      if (event.type === 'transcript_partial' && rows.has(key) && !rows.get(key).partial) return;
      for (const [id,row] of rows) if (row.preliminary && row.segment === event.segment && row.speaker === event.speaker) rows.delete(id);
      rows.set(key, {...event, partial:event.type === 'transcript_partial'});
    } else if (event.type === 'transcript_edit' && rows.has(key)) rows.set(key, {...rows.get(key), text:event.text});
    else if (event.type === 'error') throw new Error(event.message || t('服务出错'));
    render();
  }
  async function release() {
    node?.disconnect(); source?.disconnect(); stream?.getTracks().forEach(t => t.stop());
    if (context && context.state !== 'closed') await context.close();
  }
  async function poll() {
    try {
      while (active) {
        const result = await request('poll');
        for (const event of result.events) receive(event);
        if (result.finished) { active = false; await release(); el('status').textContent = t('会话已结束，可导出结果。'); break; }
        await new Promise(resolve => setTimeout(resolve, 200));
      }
    } catch (error) { el('status').textContent = error.message; active = false; await release(); request('stop').catch(() => {}); }
    finally { el('start').disabled = false; el('stop').disabled = true; }
  }
  el('save').onclick = async () => {
    try { await request('key', {key:el('key').value.trim()}); el('key').value = ''; el('status').textContent = t('密钥已保存在本机。'); }
    catch(error) { el('status').textContent = error.message; }
  };
  el('start').onclick = async () => {
    el('start').disabled = true;
    try {
      stream = await navigator.mediaDevices.getUserMedia({audio:true});
      context = new AudioContext(); await context.audioWorklet.addModule('/recording/pcm-worklet.js');
      session = (await request('start')).session;
      roster = []; rows.clear(); enrollments.clear(); memories = {}; render();
      active = true; stopping = false; pending = 0; chain = Promise.resolve();
      source = context.createMediaStreamSource(stream); node = new AudioWorkletNode(context, 'pcm-capture');
      node.port.onmessage = ({data}) => {
        if (!(data instanceof ArrayBuffer) || !active) return;
        if (++pending > 20) { active = false; release(); request('stop').catch(() => {}); el('status').textContent = t('网络传输过慢，录音已停止，结果可能不完整。'); return; }
        const audio = btoa(String.fromCharCode(...new Uint8Array(data)));
        chain = chain.then(() => request('chunk', {audio})).catch(error => { active = false; release(); request('stop').catch(() => {}); el('status').textContent = error.message; }).finally(() => pending--);
      };
      source.connect(node); node.connect(context.destination); await context.resume();
      el('stop').disabled = false; el('status').textContent = t('正在录音并等待说话人注册…'); poll();
    } catch(error) { await release(); if (session) request('stop').catch(() => {}); el('status').textContent = error.message; el('start').disabled = false; }
  };
  el('stop').onclick = async () => {
    if (stopping) return; stopping = true; el('stop').disabled = true;
    try {
      source.disconnect();
      await new Promise(resolve => { node.port.addEventListener('message', function flushed(e) { if (e.data === 'flushed') { node.port.removeEventListener('message', flushed); resolve(); } }); node.port.postMessage('flush'); });
      await release(); await chain; await request('stop'); el('status').textContent = t('音频已发送，等待最终转写和修正…');
    } catch(error) { el('status').textContent = error.message; }
  };
  el('export').onclick = () => {
    const url = URL.createObjectURL(new Blob([JSON.stringify({speakers:roster, transcripts:[...rows.values()], enrollments:Object.fromEntries(enrollments), memories}, null, 2)], {type:'application/json'}));
    const a = document.createElement('a'); a.href = url; a.download = 'speaker-enroll.json'; a.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  window.addEventListener('beforeunload', event => { if (active) { event.preventDefault(); event.returnValue = ''; } });
  request('status').then(result => { el('status').textContent = result.configured ? t('已配置密钥，可以开始录音。') : t('请填写 speaker-enroll 专用 API key。'); }).catch(error => { el('status').textContent = error.message; });
})();
