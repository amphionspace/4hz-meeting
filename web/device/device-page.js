'use strict';

// 设备管理页：Web Bluetooth、安卓和 iOS 壳只负责设备能力，页面按同一份状态渲染。
// 状态里没有的字段一律降级显示，不推测；新增动作只在状态声明支持时出现。
function mountDevicePage(root, send) {
  let state = {};
  let confirmRemove = null;
  let showOthers = false;
  let limit = 20;
  let fetching = null;
  const fetched = new Map();
  const cache = new Map();
  const SVG = 'http://www.w3.org/2000/svg';
  const ICONS = {
    pen: ['M8 2.5h8a2.5 2.5 0 0 1 2.5 2.5v14a2.5 2.5 0 0 1-2.5 2.5H8A2.5 2.5 0 0 1 5.5 19V5A2.5 2.5 0 0 1 8 2.5Z',
      'M12 7.5v4', 'M9.5 10a2.5 2.5 0 0 0 5 0', 'M10 17.5h4'],
    file: ['M6 3.5h8l4 4v13H6z', 'M14 3.5v4h4', 'M9 15v-2', 'M12 17v-6', 'M15 15v-2'],
    check: ['M5 12.5l4.5 4.5L19 7.5'],
    refresh: ['M19 12a7 7 0 1 1-2.05-4.95', 'M19 4.5v4h-4'],
    alert: ['M12 4 2.8 19.5h18.4Z', 'M12 10v4.5', 'M12 17.2v.1'],
    chevron: ['M8 10l4 4 4-4'],
    bluetooth: ['M7 7.5l10 9-5 4.5v-18l5 4.5-10 9'],
    trash: ['M5 7h14', 'M10 4h4', 'M7 7l1 13h8l1-13', 'M10.5 11v5.5', 'M13.5 11v5.5']
  };

  function element(tag, text, style) {
    const node = document.createElement(tag);
    if (style) node.className = style;
    if (text != null) node.textContent = text;
    return node;
  }
  function block(style, ...nodes) {
    const node = element('div', null, style);
    node.append(...nodes.filter(Boolean));
    return node;
  }
  function icon(name, style = '') {
    const svg = document.createElementNS(SVG, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('class', ('device-icon ' + style).trim());
    for (const d of ICONS[name]) {
      const path = document.createElementNS(SVG, 'path');
      path.setAttribute('d', d);
      svg.append(path);
    }
    return svg;
  }
  function note(text, style = '') {
    return element('p', text, ('device-note ' + style).trim());
  }
  function button(text, action, id = '', style = '', disabled = Boolean(state.busy)) {
    const node = element('button', text, ('device-button ' + style).trim());
    node.type = 'button';
    node.disabled = disabled;
    node.dataset.key = text + '|' + (typeof action === 'string' ? action : '') + '|' + id;
    node.onclick = () => {
      if (typeof action === 'function') return action();
      if (action === 'fetch') fetching = id;
      send(action, id);
    };
    return node;
  }
  function spinner() {
    const node = element('span', null, 'device-spinner');
    node.setAttribute('aria-hidden', 'true');
    return node;
  }
  function section(title, extra) {
    const head = block('device-section-head', element('h3', title), extra);
    return head;
  }
  function bar(fraction, label, style = '') {
    const track = element('div', null, ('device-bar ' + style).trim());
    const fill = element('div', null, 'device-bar-fill');
    const percent = Math.max(0, Math.min(100, Math.round(fraction * 100)));
    fill.style.width = percent + '%';
    track.setAttribute('role', 'progressbar');
    track.setAttribute('aria-valuemin', '0');
    track.setAttribute('aria-valuemax', '100');
    track.setAttribute('aria-valuenow', String(percent));
    track.setAttribute('aria-label', label);
    track.append(fill);
    return track;
  }

  // ---------- 数据整理（结构化字段优先，旧版只给拼好的 info 字符串） ----------
  function mb(text) {
    const match = /(\d+)\s*GB(?:\s*(\d+)\s*MB)?/.exec(text || '');
    return match ? Number(match[1]) * 1024 + Number(match[2] || 0) : null;
  }
  function details(next) {
    const parts = String(next.info || '').split(' · ').filter(Boolean);
    const out = {battery: null, firmware: null, format: null, free: null, total: null, rest: []};
    for (const part of parts) {
      let match;
      if ((match = /^电量\s*(\d+)%$/.exec(part))) out.battery = Number(match[1]);
      else if ((match = /^固件\s*(.+)$/.exec(part))) out.firmware = match[1];
      else if (/^(MP3|WAV|OPUS\w*|未知格式)$/.test(part)) out.format = part;
      else if ((match = /^可用\s*(.+?)，共\s*(.+)$/.exec(part)) && mb(match[1]) != null && mb(match[2])) {
        out.free = mb(match[1]);
        out.total = mb(match[2]);
      } else out.rest.push(part);
    }
    if (Number.isFinite(next.battery)) out.battery = next.battery;
    if (next.firmware) out.firmware = next.firmware;
    if (next.format) out.format = next.format;
    if (next.storage?.total > 0 && next.storage.free >= 0) {
      out.free = next.storage.free / 1048576;
      out.total = next.storage.total / 1048576;
    }
    return out;
  }
  function gb(value) {
    if (value < 1024) return Math.round(value) + ' MB';
    const n = value / 1024;
    return (n >= 10 ? Math.round(n) : Math.round(n * 10) / 10) + ' GB';
  }
  function bytes(size) {
    if (!(size >= 0)) return '';
    if (size < 1048576) return Math.max(1, Math.ceil(size / 1024)) + ' KB';
    if (size < 1073741824) return (size / 1048576).toFixed(1) + ' MB';
    return (size / 1073741824).toFixed(2) + ' GB';
  }
  function duration(seconds) {
    const s = Math.max(0, Math.round(seconds || 0));
    const pad = n => String(n).padStart(2, '0');
    if (s < 60) return s + ' 秒';
    if (s < 3600) return Math.floor(s / 60) + ' 分 ' + pad(s % 60) + ' 秒';
    return Math.floor(s / 3600) + ' 小时 ' + pad(Math.floor(s / 60) % 60) + ' 分';
  }
  function clock(seconds) {
    const s = Math.max(0, seconds || 0);
    return [Math.floor(s / 3600), Math.floor(s / 60) % 60, s % 60].map(n => String(n).padStart(2, '0')).join(':');
  }
  // 录音时间：优先状态里的 time（毫秒时间戳），其次文件名里的 YYYYMMDD[_]HHMMSS。
  function recordedAt(item) {
    let date = null;
    if (item.time > 0) date = new Date(item.time);
    else {
      const m = /(20\d{2})[-_]?(\d{2})[-_]?(\d{2})[-_T ]?(\d{2})[-_:]?(\d{2})/.exec(item.name);
      if (m && +m[2] >= 1 && +m[2] <= 12 && +m[3] >= 1 && +m[3] <= 31 && +m[4] < 24 && +m[5] < 60) {
        date = new Date(+m[1], m[2] - 1, +m[3], +m[4], +m[5]);
      }
    }
    if (!date || isNaN(date)) return '';
    const now = new Date();
    const pad = n => String(n).padStart(2, '0');
    const time = pad(date.getHours()) + ':' + pad(date.getMinutes());
    const day = date.getFullYear() === now.getFullYear() ? '' : date.getFullYear() + '年';
    return day + (date.getMonth() + 1) + '月' + date.getDate() + '日 ' + time;
  }
  const plain = name => String(name || '').replace(/[/\\]/g, '_');
  function isPen(device) {
    return typeof device.pen === 'boolean' ? device.pen : /^AI\s*PEN\b/i.test(device.label || '');
  }
  function splitLabel(label) {
    const [name, ...rest] = String(label || '录音背贴').split(' · ');
    return {name, serial: rest.join(' · ')};
  }

  // ---------- 各区块 ----------
  function alertBlock(error, settings) {
    const box = block('device-alert', icon('alert'), block('device-alert-body', element('p', error),
      settings ? button('去设置', 'settings', '', 'device-small', false) : null));
    box.setAttribute('role', 'alert');
    return box;
  }
  function busyBlock(text) {
    const box = block('device-busy', spinner(), element('span', text));
    box.setAttribute('role', 'status');
    return box;
  }
  function knownRow(device) {
    const {name, serial} = splitLabel(device.label);
    const head = block('device-row', block('device-avatar', icon('pen')),
      block('device-name', element('strong', name), note(serial ? '编号 ' + serial : '未连接')));
    if (confirmRemove === device.id) {
      return block('device-item device-confirm', head,
        note('移除后需要重新搜索才能连接。背贴里的录音不受影响。'),
        block('device-actions device-end',
          button('取消', () => { confirmRemove = null; render(state, true); }, '', 'device-quiet', false),
          button('确认移除', 'forget', device.id, 'device-danger')));
    }
    const remove = button('', () => { confirmRemove = device.id; render(state, true); }, device.id, 'device-icon-button');
    remove.dataset.key = 'remove|' + device.id;
    remove.setAttribute('aria-label', '移除');
    remove.title = '移除设备';
    remove.append(icon('trash'));
    head.append(block('device-actions device-nowrap', remove, button('连接', 'reconnect', device.id, 'device-secondary')));
    return block('device-item', head);
  }
  function knownBlock(known) {
    return block('device-section', section('我的设备'),
      block('device-card device-list', ...known.map(knownRow)),
      note('连接前请先按一下背贴按键唤醒设备。'));
  }
  function guideBlock(next, compact) {
    const card = block('device-card device-guide' + (next.scanning ? ' is-scanning' : ''));
    if (!compact && !next.unsupported) {
      card.append(block('device-radar', block('device-avatar device-avatar-lg', icon('pen'))),
        element('h3', next.scanning ? '正在搜索附近的背贴' : '连接录音背贴'));
      const steps = element('ol', null, 'device-steps');
      for (const text of ['按一下背贴按键，唤醒设备', '让背贴靠近手机', '背贴同一时间只能连接一台设备，请先在其他手机上断开']) {
        steps.append(element('li', text));
      }
      card.append(steps);
    }
    if (!compact && next.unsupported) card.append(block('device-avatar device-avatar-lg device-center', icon('bluetooth')), element('h3', '无法在这里连接背贴'));
    if (next.help) card.append(note(next.help));
    if (!next.unsupported) {
      const scan = button(next.scanning ? '正在搜索…' : '搜索背贴', 'scan', '', 'device-primary device-wide',
        Boolean(next.scanning || next.busy));
      if (next.scanning) scan.prepend(spinner());
      card.append(scan);
    }
    if (!compact) return card;
    card.className = 'device-section device-compact';
    if (!next.candidates?.length) card.prepend(section('添加背贴'));
    return card;
  }
  function candidateRow(device, other) {
    const {name, serial} = splitLabel(device.label);
    const sub = other ? '不是 AI PEN 背贴，通常无需连接' : serial ? '编号 ' + serial : '可连接';
    return block('device-item', block('device-row', block('device-avatar' + (other ? ' is-muted' : ''), icon(other ? 'bluetooth' : 'pen')),
      block('device-name', element('strong', other ? device.label : name), note(sub)),
      button('连接', 'connect', device.id, other ? 'device-quiet' : 'device-secondary')));
  }
  function resultsBlock(candidates, scanning) {
    const pens = candidates.filter(isPen);
    const others = candidates.filter(d => !isPen(d));
    const box = block('device-section');
    box.append(section('附近的背贴', scanning ? block('device-inline', spinner(), element('span', '搜索中', 'device-note')) : null));
    if (pens.length) box.append(block('device-card device-list', ...pens.map(d => candidateRow(d, false))));
    else box.append(note(scanning ? '还没有发现背贴，请确认背贴已唤醒。' : '没有发现 AI PEN 背贴，请唤醒背贴后重新搜索。', 'device-empty-line'));
    if (others.length) {
      const toggle = button((showOthers ? '收起' : '显示') + '其他蓝牙设备（' + others.length + '）',
        () => { showOthers = !showOthers; render(state, true); }, '', 'device-disclosure', false);
      toggle.setAttribute('aria-expanded', String(showOthers));
      toggle.append(icon('chevron', showOthers ? 'is-open' : ''));
      box.append(toggle);
      if (showOthers) box.append(block('device-card device-list device-others', ...others.map(d => candidateRow(d, true))));
    }
    return box;
  }
  function battery(level) {
    const svg = document.createElementNS(SVG, 'svg');
    svg.setAttribute('viewBox', '0 0 26 14');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('class', 'device-battery' + (level <= 20 ? ' is-low' : ''));
    const shell = document.createElementNS(SVG, 'rect');
    for (const [k, v] of Object.entries({x: 1, y: 1, width: 21, height: 12, rx: 3})) shell.setAttribute(k, v);
    const tip = document.createElementNS(SVG, 'path');
    tip.setAttribute('d', 'M24 5v4');
    const fill = document.createElementNS(SVG, 'rect');
    for (const [k, v] of Object.entries({x: 3, y: 3, width: Math.max(1, 17 * level / 100), height: 8, rx: 1.5})) fill.setAttribute(k, v);
    fill.setAttribute('class', 'device-battery-fill');
    svg.append(shell, tip, fill);
    return svg;
  }
  function deviceCard(next) {
    const info = details(next);
    const {name, serial} = splitLabel(next.device);
    const pill = next.connected
      ? (next.responsive === false
        ? element('span', '无响应', 'device-pill is-warn')
        : element('span', '已连接', 'device-pill is-on'))
      : block('device-pill', spinner(), element('span', '正在连接'));
    const card = block('device-card device-hero',
      block('device-row', block('device-avatar', icon('pen')),
        block('device-name', element('strong', name), serial ? note('编号 ' + serial) : null), pill));
    if (next.connected) {
      const facts = block('device-facts');
      if (info.battery != null) {
        const item = block('device-fact', battery(info.battery), element('span', info.battery + '%'));
        item.setAttribute('aria-label', '电量 ' + info.battery + '%');
        item.setAttribute('role', 'img');
        facts.append(item);
      }
      if (info.firmware) facts.append(element('span', '固件 ' + info.firmware, 'device-fact'));
      if (info.format) facts.append(element('span', '格式 ' + info.format, 'device-fact'));
      if (facts.childElementCount) card.append(facts);
      if (info.total) {
        const used = Math.max(0, info.total - info.free);
        card.append(block('device-storage',
          block('device-storage-head', element('span', '存储空间'), element('span', '可用 ' + gb(info.free) + ' / 共 ' + gb(info.total))),
          bar(used / info.total, '已用存储', used / info.total > 0.9 ? 'is-warn' : '')));
      }
      if (info.rest.length) card.append(note(info.rest.join(' · ')));
      card.append(block('device-actions device-split',
        button('刷新状态', 'refresh', '', 'device-quiet'),
        button('断开连接', 'disconnect', '', 'device-quiet', false)));
    } else {
      card.append(note('请保持背贴唤醒并靠近手机。'),
        block('device-actions device-end', button('取消连接', 'disconnect', '', 'device-quiet', false)));
    }
    return card;
  }
  // 背贴休眠后手机无法唤醒它，只能挂起等待：用户按键后系统自动连上。
  function waitBlock(next) {
    const pill = block('device-pill', spinner(), element('span', '等待唤醒'));
    // 保存了多台：同时等，哪台先按键就连哪台
    const several = (next.waitingFor || []).length > 1;
    if (several) {
      const names = next.waitingFor.map(label => splitLabel(label).serial || splitLabel(label).name).join('、');
      return block('device-card device-hero',
        block('device-row', block('device-avatar', icon('pen')),
          block('device-name', element('strong', next.waitingFor.length + ' 台背贴'), note(names)), pill),
        note('按一下任意一台背贴的按键，手机会连上那一台；同一时间只连一台。要指定某一台，在下面「我的设备」里点「连接」。'),
        block('device-actions device-end', button('取消', 'disconnect', '', 'device-quiet', false)));
    }
    const {name, serial} = splitLabel(next.device);
    return block('device-card device-hero',
      block('device-row', block('device-avatar', icon('pen')),
        block('device-name', element('strong', name), serial ? note('编号 ' + serial) : null), pill),
      note('按一下背贴按键，手机会自动连上。背贴空闲约 5 分钟会自动休眠，休眠后同样按键即可。'),
      block('device-actions device-end', button('取消', 'disconnect', '', 'device-quiet', false)));
  }
  // 只改计时文字和走秒基准，不重建录音卡，避免背贴每 0.5 秒上报时按钮被替换。
  function syncClock(card, status) {
    const time = card.querySelector('.device-clock');
    if (!time || !status) return;
    if (status.mode === 1 && state.responsive !== false) {
      time.dataset.base = status.seconds;
      time.dataset.at = status.at || Date.now();
    } else {
      delete time.dataset.base;
      delete time.dataset.at;
    }
    time.textContent = status.mode ? clock(status.seconds) : '00:00:00';
  }
  function controlBlock(status) {
    const card = block('device-card device-control');
    if (!status) {
      card.append(note('暂时读不到录音状态。'), button('刷新状态', 'refresh', '', 'device-secondary'));
      return block('device-section', section('录音'), card);
    }
    const {mode, seconds, source} = status;
    const switching = state.switching;
    const label = ['待机', '录音中', '已暂停'][mode] || '待机';
    const tone = ['is-idle', 'is-live', 'is-paused'][mode] || 'is-idle';
    const sourceLabel = ['三麦', '会议', '通话'][source];
    const head = block('device-control-head ' + tone,
      block('device-mode', element('span', null, 'device-dot'), element('span', label)),
      mode && sourceLabel ? element('span', sourceLabel + '模式', 'device-note') : null);
    head.setAttribute('role', 'status');
    if (switching != null) head.append(block('device-note device-switching', spinner(),
      element('span', ['正在停止…', '正在开始…', '正在暂停…'][switching] || '正在切换…')));
    const time = element('p', mode ? clock(seconds) : '00:00:00', 'device-clock' + (mode ? '' : ' is-idle'));
    // 录音中本地走秒，心跳或主动上报到来时以背贴给的时长校正。
    if (mode === 1 && state.responsive !== false) {
      time.dataset.base = seconds;
      time.dataset.at = status.at || Date.now();
    }
    card.append(head, time);
    if (state.responsive === false) card.append(note('背贴暂时没有应答，显示的是最后一次读到的状态。请靠近手机或按一下背贴按键。'));
    const actions = block('device-actions device-grow');
    if (mode === 0) actions.append(button('开始录音', 'control', 1, 'device-primary'));
    else {
      actions.append(button(mode === 1 ? '暂停' : '继续', 'control', mode === 1 ? 2 : 3, 'device-secondary'),
        button('停止录音', 'control', 0, 'device-stop'));
    }
    card.append(actions);
    if (!mode) card.append(note('录音保存在背贴上，结束后可在下方下载。'));
    return block('device-section', section('录音'), card);
  }
  function recordingRow(item, index, downloadState) {
    const when = recordedAt(item);
    const meta = [duration(item.seconds), bytes(item.size)].filter(Boolean).join(' · ');
    const metaLine = note(meta, 'device-ellipsis');
    const name = block('device-name', element('strong', when || item.name, 'device-ellipsis'), metaLine);
    if (when) name.append(element('p', item.name, 'device-filename device-ellipsis'));
    const row = block('device-row', block('device-avatar is-file', icon('file')), name);
    const item$ = block('device-item');
    if (downloadState.active === item.name) {
      const percent = Math.floor((downloadState.progress || 0) * 100);
      item$.append(row, block('device-progress', bar(downloadState.progress || 0, '下载进度'),
        element('span', percent + '%', 'device-note'),
        button(state.cancel ? '取消' : '取消下载', state.cancel ? 'cancel' : 'disconnect', '', 'device-quiet device-small', false)));
      metaLine.textContent = '正在下载 · ' + meta;
      if (!state.cancel) item$.append(note('取消会断开背贴连接。', 'device-tiny'));
      return item$;
    }
    if (item.synced && !downloadState.done.has(plain(item.name)) && !item.downloaded) {
      // 已经自动取回并转写过：标出来，仍可手动下载原文件
      metaLine.replaceChildren(block('device-tag', icon('check'), element('span', '已转写')), document.createTextNode(' · ' + meta));
      row.append(button('下载', 'fetch', item.name, 'device-quiet device-small'));
    } else if (downloadState.done.has(plain(item.name)) || item.downloaded) {
      metaLine.replaceChildren(block('device-tag', icon('check'), element('span', '已下载')), document.createTextNode(' · ' + meta));
      row.append(button('重新下载', 'fetch', item.name, 'device-quiet device-small'));
    } else {
      const fetch = button('下载', 'fetch', item.name, 'device-secondary device-small');
      fetch.setAttribute('aria-describedby', 'device-file-' + index);
      name.firstChild.id = 'device-file-' + index;
      row.append(fetch);
    }
    item$.append(row);
    return item$;
  }
  function filesBlock(next) {
    const files = next.files;
    const head = section('背贴录音' + (files ? ' ' + files.length : ''),
      files ? button('刷新列表', 'list', '', 'device-quiet device-small') : null);
    const box = block('device-section', head);
    if (next.status?.mode) {
      box.append(block('device-card device-empty', note((next.status?.mode === 2 ? '录音已暂停' : '正在录音') + '。停止录音后可查看和下载录音。')));
      return box;
    }
    if (!files) {
      const reading = next.busy && next.progress == null;
      box.append(block('device-card device-empty', note(reading ? '正在读取录音列表…' : '还没有读取录音列表。'),
        reading ? null : button('读取录音列表', 'list', '', 'device-secondary')));
      return box;
    }
    if (!files.length) {
      box.append(block('device-card device-empty', note('背贴里还没有录音。')));
      return box;
    }
    const active = next.progress != null ? (next.downloading || fetching) : null;
    const done = fetched.get(next.device) || new Set();
    const list = block('device-card device-list device-files',
      ...files.slice(0, limit).map((f, i) => recordingRow(f, i, {active, progress: next.progress, done})));
    box.append(list);
    if (files.length > limit) {
      box.append(button('显示更多（还有 ' + (files.length - limit) + ' 条）', () => { limit += 20; render(state, true); }, '', 'device-quiet device-wide', false));
    }
    return box;
  }
  function downloadBlock(next) {
    const file = next.download;
    const card = block('device-card device-result',
      block('device-row', block('device-avatar is-ok', icon('check')),
        block('device-name', element('strong', file.saved ? '已保存到手机' : '录音已下载'),
          note(file.name, 'device-ellipsis'), file.source ? note('来自 ' + file.source) : null)));
    if (!file.playable) card.append(note('这条录音的格式无法在本机播放或转写，可以保存原文件。'));
    const actions = block('device-actions device-grow');
    if (!file.saved) actions.append(button(file.playable ? '保存录音' : '保存原文件', 'save', '', 'device-secondary'));
    if (file.playable && (file.saved || file.directImport)) {
      actions.append(button(next.importLabel || (next.configured ? '导入转写' : '配置转写服务'), 'import', '', 'device-primary'));
    }
    if (actions.childElementCount) card.append(actions);
    return card;
  }
  function settingSwitch(label, on, onToggle) {
    const toggle = element('button', null, 'device-switch');
    toggle.type = 'button';
    toggle.setAttribute('role', 'switch');
    toggle.setAttribute('aria-checked', String(on));
    toggle.setAttribute('aria-label', label);
    toggle.append(element('span', null, 'device-switch-thumb'));
    toggle.onclick = onToggle;
    return toggle;
  }
  function settingsBlock(usb, penButton) {
    const rows = [];
    // 背贴按键录音（仅原生 App 提供）：默认连上后自动取回并转写；关掉后只留在背贴上
    const auto = penButton !== 'none';
    if (penButton != null) rows.push(block('device-row device-setting',
      block('device-name', element('strong', '按键录音自动转写'),
        note(auto ? '在背贴上按键录的音，连上手机后自动取回并转写' : '按键录的音只保存在背贴上，可在上方手动下载')),
      settingSwitch('按键录音自动转写', auto, () => send('penButton', auto ? 'none' : 'import'))));
    if (usb != null) rows.push(usbBlock(usb));
    if (!rows.length) return null;
    return block('device-section', section('设备设置'), block('device-card device-list', ...rows));
  }
  function usbBlock(usb) {
    const toggle = element('button', null, 'device-switch');
    toggle.type = 'button';
    toggle.setAttribute('role', 'switch');
    toggle.setAttribute('aria-checked', String(usb));
    toggle.setAttribute('aria-label', 'USB 传输');
    toggle.dataset.key = 'usb-switch';
    toggle.disabled = Boolean(state.busy);
    toggle.append(element('span', null, 'device-switch-thumb'));
    toggle.onclick = () => send('usb', usb ? 0 : 1);
    return block('device-row device-setting',
      block('device-name', element('strong', 'USB 传输'),
        note(usb ? '插线后，电脑可直接读取背贴录音' : '插线时只充电，电脑读取不到录音')), toggle);
  }

  // ---------- 渲染：按区块签名复用节点，避免扫描或下载时整页重绘、焦点丢失 ----------
  function piece(key, data, build) {
    const sig = JSON.stringify(data);
    const hit = cache.get(key);
    if (hit && hit.sig === sig) return hit.node;
    const node = build();
    node.dataset.section = key;
    cache.set(key, {sig, node});
    return node;
  }
  function render(next, local = false) {
    if (next.device !== state.device || !next.files) limit = 20;
    // 等待唤醒时也列出「我的设备」，确认移除不能被清掉
    if ((next.device && !next.waiting) || !next.known?.some(d => d.id === confirmRemove)) confirmRemove = null;
    if (next.progress == null) fetching = null;
    if (next.download?.name && next.device && (!next.download.source || next.download.source === next.device)) {
      if (!fetched.has(next.device)) fetched.set(next.device, new Set());
      fetched.get(next.device).add(plain(next.download.name));
    }
    if (!next.candidates?.length) showOthers = false;
    state = next;
    if (local) cache.clear();
    const active = state.downloading || fetching;
    const inRow = state.progress != null && state.connected && !state.status?.mode && state.files?.some(f => f.name === active);
    const busy = state.busy && !inRow ? state.busy + (state.progress != null ? ' ' + Math.floor(state.progress * 100) + '%' : '') : '';
    const uiBusy = Boolean(state.busy);
    const nodes = [];
    if (state.error) nodes.push(piece('alert', [state.error, state.settings], () => alertBlock(state.error, state.settings)));
    else if (state.settings) nodes.push(piece('alert', ['settings'], () => alertBlock('需要蓝牙权限才能搜索和连接背贴。', true)));
    if (busy) {
      const cancel = state.progress != null && !inRow;
      nodes.push(piece('busy', [busy, cancel, state.cancel], () => {
        const box = busyBlock(busy);
        if (cancel) box.append(button(state.cancel ? '取消' : '取消下载', state.cancel ? 'cancel' : 'disconnect', '', 'device-quiet device-small device-push', false));
        return box;
      }));
    }
    if (state.device && state.waiting) {
      nodes.push(piece('wait', [state.device, (state.waitingFor || []).join('|')], () => waitBlock(state)));
      const known = state.known || [];
      if (known.length > 1) nodes.push(piece('known', [known, confirmRemove, uiBusy], () => knownBlock(known)));
    } else if (state.device) {
      nodes.push(piece('device', [state.device, state.connected, state.responsive, state.info, state.battery, state.firmware,
        state.format, state.storage, uiBusy], () => deviceCard(state)));
      if (state.connected) {
        const status = state.status;
        const control = piece('control', [status ? [status.mode, status.source] : null, uiBusy, state.responsive, state.switching],
          () => controlBlock(status));
        syncClock(control, status);
        nodes.push(control);
        if (state.download) nodes.push(piece('download', [state.download, state.importLabel, state.configured, uiBusy], () => downloadBlock(state)));
        nodes.push(piece('files', [state.files, state.status?.mode, state.progress, state.downloading, fetching,
          state.cancel, state.busy, limit, [...(fetched.get(state.device) || [])]], () => filesBlock(state)));
        if (state.usb != null || state.penButton != null)
          nodes.push(piece('settings', [state.usb, state.penButton, uiBusy], () => settingsBlock(state.usb, state.penButton)));
      }
    } else {
      if (state.download) nodes.push(piece('download', [state.download, state.importLabel, state.configured, uiBusy], () => downloadBlock(state)));
      const known = state.known || [];
      if (known.length) nodes.push(piece('known', [known, confirmRemove, uiBusy], () => knownBlock(known)));
      const found = Boolean(state.candidates?.length);
      const compact = known.length > 0 || found;
      if (found) {
        nodes.push(piece('results', [state.candidates, state.scanning, showOthers, uiBusy],
          () => resultsBlock(state.candidates, state.scanning)));
      }
      nodes.push(piece('guide', [compact, found, state.scanning, state.busy, state.help, state.unsupported],
        () => guideBlock(state, compact)));
    }
    const focused = root.contains(document.activeElement) ? document.activeElement.dataset?.key : null;
    nodes.forEach((node, i) => {
      if (root.children[i] !== node) root.insertBefore(node, root.children[i] || null);
    });
    while (root.children.length > nodes.length) root.lastElementChild.remove();
    for (const [key, hit] of cache) if (!nodes.includes(hit.node)) cache.delete(key);
    if (focused && !root.contains(document.activeElement)) {
      [...root.querySelectorAll('button')].find(b => b.dataset.key === focused && !b.disabled)?.focus();
    }
  }
  setInterval(() => {
    const time = root.querySelector('.device-clock[data-base]');
    if (time) time.textContent = clock(Number(time.dataset.base) + Math.floor((Date.now() - Number(time.dataset.at)) / 1000));
  }, 1000);
  return next => render(next || {});
}
