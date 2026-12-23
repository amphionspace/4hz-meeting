'use strict';
// 会后整理一条录音的说话人（录音详情的「整理说话人」）：合并两个标签、逐句改归属、写回大模型从发言里认出的姓名。
// 原声不变，只改本地这条录音的片段归属和名字；改完按当前名字重新生成转写文字。
// 用到 app.js 里的 database / request / done / speakerDisplay / speakerKey，调用时它们都已就绪。
(() => {
  // WebKit（Mac 版的 WKWebView）里，把上次运行时存下的音频原样写回同一条记录：写入照样成功，但这次运行里这条记录的音频就读不出来了，
  // 重启 app 才恢复。所以写回前把记录里的音频都换成内存里的新副本。
  async function fresh(value) {
    if (value instanceof Blob) return new Blob([await value.arrayBuffer()], {type: value.type});
    if (Array.isArray(value)) return Promise.all(value.map(fresh));
    if (value && typeof value === 'object') { const out = {}; for (const [k, v] of Object.entries(value)) out[k] = await fresh(v); return out; }
    return value;
  }
  // 事务里不能等异步读音频：先在事务外做好副本，事务里重读记录后，把同一位置、大小和类型都对得上的音频换成副本。
  const reuse = (value, copy) => value instanceof Blob ? (copy instanceof Blob && copy.size === value.size && copy.type === value.type ? copy : value)
    : Array.isArray(value) ? value.map((v, i) => reuse(v, copy?.[i])) : value && typeof value === 'object' ? Object.fromEntries(Object.entries(value).map(([k, v]) => [k, reuse(v, copy?.[k])])) : value;

  // 片段显示的说话人名字：本次录音里手动改的名字 > 服务端或大模型给的名字 > 编号。详情、发言时间轴、转写文字都用这一份。
  // 旧版本存下的录音里，会后认出的名字记在 speakers[编号].from.name（人物识别已下线，只读不写）。
  const legacyName = (recording, label) => String(recording.speakers?.[label]?.from?.name || '').trim();
  const nameIn = (recording, segment, {fallback} = {}) => speakerDisplay(speakerKey(segment.speaker),
    segment.speakerName || legacyName(recording, segment.speaker) || (fallback ?? formatSpeakerLabel(segment.speaker)), recording.speakerNames || {});
  // 存进录音的转写文字：没起名的人始终用中文默认名（storedSpeakerLabel），和会议中保存的一致，不随界面语言变。
  const transcriptOf = r => (r.segments || []).filter(x => x && x.text).map(x => x.speaker ? `${nameIn(r, x, {fallback: storedSpeakerLabel(x.speaker)})}：${x.text}` : x.text).join('\n');
  const labelsOf = r => [...new Set((r.segments || []).map(s => s?.speaker).filter(Boolean))];

  // change(recording) 返回是否改动：先在读出的副本上判断并复制音频，再在一个事务里重读、改、写回，期间别处写入的内容不会被覆盖。
  async function update(id, change) {
    const snapshot = await request(database.transaction('recordings').objectStore('recordings').get(id));
    if (!snapshot || !change(snapshot)) return false;
    const copy = await fresh(snapshot), tx = database.transaction('recordings', 'readwrite'), store = tx.objectStore('recordings');
    const r = await request(store.get(id));
    let changed = false;
    if (r && change(r)) { r.transcript = transcriptOf(r); store.put(reuse(r, copy)); changed = true; }
    await done(tx);
    return changed;
  }

  // 单句改归属：把第 index 个片段改到本次录音的另一个说话人，或 'new' 新开一个。
  async function moveSegment(id, index, target) {
    let label = null;
    await update(id, r => {
      const seg = r.segments?.[index], labels = labelsOf(r);
      if (!seg?.speaker) return false;
      const to = target === 'new' ? String(Math.max(0, ...labels.map(Number).filter(Number.isFinite)) + 1) : String(target);
      if ((target !== 'new' && !labels.includes(to)) || seg.speaker === to) return false;
      seg.speaker = to;
      seg.speakerName = (r.segments || []).find(s => s !== seg && s?.speaker === to && s.speakerName)?.speakerName || '';
      label = to;
      return true;
    });
    return label;
  }

  // 合并一次录音中的两个说话人标签：from 的话和发言轨迹都并到 target 名下。
  async function mergeSpeakers(id, from, target) {
    if (!id || !from || !target || from === target) return false;
    return update(id, r => {
      const labels = labelsOf(r);
      if (!labels.includes(from) || !labels.includes(target)) return false;
      for (const segment of r.segments || []) if (segment.speaker === from) { segment.speaker = target; segment.speakerName = ''; }
      for (const turn of r.turns || []) if (turn.speaker === from) turn.speaker = target;
      if (r.speakerNames?.[from] && !r.speakerNames?.[target]) r.speakerNames[target] = r.speakerNames[from];
      if (r.speakerNames) delete r.speakerNames[from];
      return true;
    });
  }

  // 大模型从转写里认出的姓名（见 name-finder.js）写回：只补还没有名字的说话人，手动改过名或已有名字的都不动。
  async function applyNames(id, found) {
    if (!id || !found?.length) return [];
    const applied = new Map();
    await update(id, r => {
      applied.clear();
      for (const p of found) {
        const segments = (r.segments || []).filter(s => s?.speaker === p.speaker);
        if (!segments.length || r.speakerNames?.[speakerKey(p.speaker)] || legacyName(r, p.speaker) || segments.some(s => s.speakerName)) continue;
        for (const s of segments) s.speakerName = p.name;
        applied.set(p.speaker, p);
      }
      return applied.size > 0;
    });
    return [...applied.values()];
  }

  window.recordingSpeakers = {nameIn, moveSegment, mergeSpeakers, applyNames};
})();
