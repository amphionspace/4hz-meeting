'use strict';
// 多音轨视图：每个说话人一条轨道，按每次发言的起止时间画色块，竖线是当前时刻。
// 数据是多人会议记下的 turns：[{speaker, start, end}]（秒）；没有的旧录音不显示。
(root => {
  const COLORS = ['#2563eb', '#d9480f', '#2b8a3e', '#9c36b5', '#c2255c', '#0b7285', '#e67700', '#5f3dc4'];
  const clock = s => { s = Math.max(0, Math.round(s)); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`; };

  // 按首次出现的顺序列出说话人，每人一组 [start, end]。
  function lanes(turns, nameOf = t => t.speaker) {
    const map = new Map();
    for (const s of turns || []) {
      if (!s?.speaker || !Number.isFinite(s.start) || !Number.isFinite(s.end) || s.start < 0 || s.start > 86400) continue;
      if (!map.has(s.speaker)) map.set(s.speaker, { speaker: s.speaker, label: '', bars: [], color: COLORS[map.size % COLORS.length] });
      const lane = map.get(s.speaker);
      lane.label = nameOf(s) || lane.label;
      lane.bars.push([s.start, Math.max(s.start, s.end)]);
    }
    return [...map.values()];
  }

  // box：容器；span：时间轴总长（秒）；head：竖线位置（秒）；onSeek(秒)：点轨道跳转，不传则不可点。
  function render(box, list, { span, head = null, onSeek = null, startTime = null } = {}, doc = root.document) {
    box.hidden = !list.length;
    if (!list.length) { box.replaceChildren(); return; }
    const total = Math.max(1, span || Math.max(...list.flatMap(l => l.bars.map(b => b[1]))));
    const pct = x => `${Math.max(0, Math.min(100, x / total * 100))}%`;
    const el = (tag, cls) => { const e = doc.createElement(tag); if (cls) e.className = cls; return e; };
    const rows = list.map(lane => {
      const row = el('div', 'lane'), who = el('span', 'lane-who'), bar = el('div', 'lane-bar');
      who.textContent = lane.label; who.title = lane.label; who.style.color = lane.color;
      for (const [a, b] of lane.bars) {
        const i = el('i'); i.style.left = pct(a); i.style.width = `max(2px, ${Math.min(100, (b - a) / total * 100)}%)`; i.style.background = lane.color;
        i.title = `${lane.label} ${clock(a)}–${clock(b)}`; bar.append(i);
      }
      if (head != null) { const h = el('span', 'lane-head'); h.style.left = pct(head); bar.append(h); }
      if (onSeek) bar.onclick = e => { const r = bar.getBoundingClientRect(); onSeek(Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)) * total); };
      row.append(who, bar); return row;
    });
    const axis = el('div', 'lane-axis'), marks = el('div');
    for (const t of [0, total / 2, total]) { const m = el('span'); m.textContent = startTime == null ? clock(t) : new Date(startTime + t * 1000).toLocaleTimeString('zh-CN', {hour12: false}); marks.append(m); }
    axis.append(el('span'), marks);
    box.classList.toggle('seekable', !!onSeek);
    box.replaceChildren(...rows, axis);
  }

  const api = { lanes, render, COLORS };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.speakerLanes = api;
})(typeof window !== 'undefined' ? window : globalThis);
