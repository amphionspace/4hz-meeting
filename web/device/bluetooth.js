'use strict';

// Web Bluetooth 串行收发，每次连接独占通知和等待中的请求。
function setupBluetooth(root, importFile) {
  const render = mountDevicePage(root, perform);
  const bluetooth = navigator.bluetooth;
  if (!bluetooth?.requestDevice) {
    return () => render({unsupported: true, help: window.isSecureContext
      ? t('此浏览器不支持蓝牙连接。可使用安卓应用，或在电脑上用 Chrome 打开。')
      : t('蓝牙连接需要 HTTPS 或本机地址。')});
  }

  const formats = ['MP3', 'WAV', 'OPUSv1', 'OPUSv2'];
  const state = {importLabel: t('导入会议'), help: t('唤醒背贴，在浏览器中选择对应的 AI PEN 设备。')};
  const known = new Map();
  let link = null;
  let file = null;
  function draw() {
    state.known = [...known.values()].map(d => ({id: d.id, label: d.name || t('录音背贴')}));
    render({...state});
  }
  // 只显示本页成功连过且浏览器仍授权的设备。
  const storageKey = 'fourhz-pen-ids';
  function persist() {
    try { localStorage.setItem(storageKey, JSON.stringify([...known.keys()])); } catch {}
  }
  async function restore() {
    try {
      const ids = JSON.parse(localStorage.getItem(storageKey) || '[]');
      if (ids.length && bluetooth.getDevices) {
        for (const device of await bluetooth.getDevices()) {
          if (ids.includes(device.id) && !known.has(device.id)) known.set(device.id, device);
        }
        draw();
      }
    } catch {}
  }

  let heartbeat = null;
  function disconnect(message = '') {
    const old = link;
    link = null;
    old?.close();
    clearTimeout(heartbeat);
    // 断开不影响背贴本身，正在进行的录音会在背贴上继续。
    if (message && state.status?.mode) message = I18N.en ? message.replace(/\.?$/, '. ') + t('背贴上的录音会继续。') : message.replace(/。?$/, '。背贴上的录音会继续。');
    Object.assign(state, {device: null, status: null, usb: null, files: null, info: '', busy: '',
      connected: false, progress: null, responsive: true, switching: null, error: message});
    draw();
  }

  async function open(device) {
    const current = new PenConnection(device, status => {
      if (link !== current) return;
      const before = state.status;
      state.status = status;
      state.responsive = true;
      if (state.switching === status.mode) state.switching = null;
      draw();
      // 在背贴上按键停止录音后，自动刷新列表把新录音带出来。
      if (before?.mode && status.mode === 0 && !state.busy) setTimeout(() => perform('list'), 600);
    }, () => {
      if (link === current) disconnect(t('连接已断开，请唤醒背贴后重连。'));
    });
    link = current;
    state.device = device.name || t('录音背贴');
    state.busy = t('正在连接背贴');
    draw();
    await current.connect();
    // 已建立 GATT 即视为连接成功；录音状态读不到也保留连接，由心跳继续补查。
    state.connected = true;
    await refresh(current);
    await syncClock(current);
    known.set(device.id, device);
    persist();
    if (state.status?.mode === 0) await list(current);
    beat(current, 0);
  }

  // 心跳兼查状态：连续两次无应答标为无响应，六次后断开；操作进行中不插队。
  function beat(current, misses) {
    heartbeat = setTimeout(async () => {
      if (link !== current) return;
      if (state.busy || !current.idle) return beat(current, misses);
      const status = await current.status().catch(() => null);
      if (link !== current) return;
      if (status) misses = 0;
      else if (++misses >= 6) return disconnect(t('背贴长时间无响应，已断开。'));
      const responsive = misses < 2;
      if (state.responsive !== responsive) {
        state.responsive = responsive;
        draw();
      }
      beat(current, misses);
    }, state.status?.mode === 1 ? 3000 : 5000);
  }

  async function refresh(current) {
    await current.status();
    let battery = await current.command(1);
    const version = await current.command(9);
    const id = await current.command(0x14);
    const capacity = await current.command(0x71);
    const settings = await current.command(0x73);
    if (battery?.[0] === 0) {
      await new Promise(resolve => setTimeout(resolve, 800));
      battery = await current.command(1);
    }
    if (current !== link) return;
    state.error = state.status ? '' : t('已连接，但暂时读不到录音状态，稍后会自动重试');
    const info = [];
    if (battery?.length === 1 && battery[0] <= 100) {
      info.push('电量 ' + (battery[0] <= 10 ? battery[0] * 10 : battery[0]) + '%');
    }
    if (version?.length === 3) info.push('固件 ' + String.fromCharCode(...version).split('').join('.'));
    if (id && formats[id[16]]) info.push(formats[id[16]]);
    if (capacity?.length === 7 && capacity[0] === 1) {
      const amount = i => capacity[i] + ' GB ' + (capacity[i + 1] * 256 + capacity[i + 2]) + ' MB';
      info.push('可用 ' + amount(4) + '，共 ' + amount(1));
    }
    state.info = info.join(' · ');
    state.usb = settings?.[0] === 1 ? true : settings?.[0] === 0 ? false : null;
  }

  // 0x91 参数：7 字节 BCD，年占两字节。校时失败不影响使用。
  async function syncClock(current) {
    const now = new Date();
    const year = now.getFullYear();
    const bcd = n => (Math.floor(n / 10) << 4) | (n % 10);
    await current.command(0x91, [Math.floor(year / 100), year % 100, now.getMonth() + 1, now.getDate(),
      now.getHours(), now.getMinutes(), now.getSeconds()].map(bcd));
  }

  async function list(current) {
    state.files = null;
    state.busy = t('正在读取录音列表');
    draw();
    const chunks = [];
    let count = null;
    let length = 0;
    // 固件 1.2.5：每个通知以 FF + 两字节大端「总长」+ 类型开头，总长是整份列表的长度。
    // 首包去掉前 3 字节、后续包去掉前 4 字节累加，等于总长时收完，最后 2 字节是校尾。
    let total = null;
    let received = 0;
    // 校尾可能跨在两个通知之间，整份收完后再从末尾去掉 2 字节。
    let trailer = 0;
    const invalid = t('录音列表接收不完整，请重新读取');
    function finish() {
      if (count == null || length < trailer) throw Error(invalid);
      const full = new Uint8Array(length);
      let offset = 0;
      for (const chunk of chunks) {
        full.set(chunk, offset);
        offset += chunk.length;
      }
      length -= trailer;
      trailer = 0;
      const data = full.slice(0, length);
      const view = new DataView(data.buffer);
      const files = [];
      offset = 0;
      while (offset < length) {
        const size = data[offset++];
        if (!size || offset + size + 16 > length) throw Error(invalid);
        const name = String.fromCharCode(...data.subarray(offset, offset + size));
        if (!/^[ -~]+$/.test(name)) throw Error(invalid);
        offset += size;
        files.push({name, format: formats[data[offset]] || t('未知格式'),
          timestamp: view.getUint32(offset + 2), size: view.getUint32(offset + 6),
          seconds: view.getUint32(offset + 10)});
        offset += 16;
      }
      if (files.length !== count) throw Error(invalid);
      return files.sort((a, b) => b.timestamp - a.timestamp);
    }
    try {
      const files = await current.receive(0x13, [], bytes => {
        const first = count == null;
        const type = bytes[3];
        const legacy = bytes[1] === 3 && bytes[2] === 0x55;
        let end = bytes.length;
        let complete = type === 0x2d;
        if (!legacy) {
          const size = bytes[1] * 256 + bytes[2];
          if (first) total = size;
          else if (size !== total) throw Error(invalid);
          received += bytes.length - (first ? 3 : 4);
          if (received > total) throw Error(invalid);
          if (received === total) { trailer = 2; complete = true; }
        }
        if (first) {
          if (type !== 0x13 || end < 6) throw Error(invalid);
          count = bytes[4] * 256 + bytes[5];
        } else if (![0x1d, 0x2d].includes(type) || end < 4) throw Error(invalid);
        const chunk = bytes.slice(first ? 6 : 4, end);
        length += chunk.length;
        if (length > count * 272 + 2) throw Error(invalid);
        chunks.push(chunk);
        if (complete) return finish();
      }, finish);
      if (current === link) state.files = files;
    } catch (error) {
      if (error.message !== invalid) throw error;
      if (current === link) state.error = invalid;
    }
  }

  async function fetchRecording(current, item) {
    if (!item?.size || item.name.length > 233) {
      state.error = t('录音为空或文件名过长，请换一条录音');
      return;
    }
    const request = [...new TextEncoder().encode(item.name), 0, 0, 0, 0];
    const parts = [];
    let size = 0;
    let percent = -1;
    state.progress = 0;
    state.busy = t('正在下载录音');
    draw();
    await current.receive(0x84, request, bytes => {
      if (bytes[1] !== 255 || bytes[2] !== 255 || bytes.length < 9 || bytes.length > 488) {
        throw Error('下载中断');
      }
      const part = bytes.slice(6, Math.min(bytes.length - 2, 6 + item.size - size));
      parts.push(part);
      size += part.length;
      if (percent !== Math.floor(size * 100 / item.size)) {
        state.progress = size / item.size;
        percent = Math.floor(state.progress * 100);
        draw();
      }
      if (size === item.size) return true;
    });
    const raw = new Blob(parts);
    const header = await raw.slice(0, 4).text();
    if (link !== current) return;
    const mime = {MP3: 'audio/mpeg', WAV: 'audio/wav'}[item.format];
    const playable = Boolean(mime && document.createElement('audio').canPlayType(mime));
    const offset = playable && header === 'mark' && size > 512 ? 512 : 0;
    file = new File([raw.slice(offset)], item.name.replace(/[/\\]/g, '_'), {type: mime || 'application/octet-stream'});
    state.download = {name: file.name, source: state.device, playable, directImport: true};
    state.progress = null;
    state.busy = t('正在确认同步结果');
    draw();
    const wifi = await current.command(0x87, [0]);
    await current.write(0xb1, [1]);
    if (link !== current) return;
    if (wifi?.[0] !== 0 || wifi[1] !== 1) state.error = t('文件已下载，背贴未确认关闭热点');
    await list(current);
  }

  async function perform(action, id) {
    if (action === 'disconnect') return disconnect();
    if (state.busy) return;
    state.error = '';
    if (action === 'forget') {
      known.delete(id);
      persist();
      return draw();
    }
    if (action === 'save') {
      const a = document.createElement('a');
      a.href = URL.createObjectURL(file);
      a.download = file.name;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 30000);
      return;
    }
    if (action === 'import') return importFile(file);
    state.busy = action === 'scan' ? t('请在浏览器中选择背贴') : t('正在等待背贴确认');
    draw();
    let current = link;
    try {
      if (action === 'scan' || action === 'reconnect') {
        const device = action === 'reconnect' ? known.get(id) : await bluetooth.requestDevice({
          filters: [{namePrefix: 'AI PEN'}, {manufacturerData: [{companyIdentifier: 0x4c57,
            dataPrefix: new TextEncoder().encode('oHhVtr')}]}],
          optionalServices: [0xfff0, 0xffe0]
        });
        const opening = open(device);
        current = link;
        await opening;
      } else if (action === 'refresh') await refresh(current);
      else if (action === 'list') await list(current);
      else if (action === 'usb') {
        const on = Number(id) === 1;
        // 固件 1.2.5 开启 USB 时不一定回 A5 00，以随后 0x73 读回的实际状态为准。
        await current.command(0xa5, [on ? 1 : 0]);
        await refresh(current);
        if (link !== current) return;
        if (state.usb !== on) state.error = t('背贴未确认 USB 设置，请刷新状态后重试');
      }
      else if (action === 'fetch') await fetchRecording(current, state.files.find(f => f.name === id));
      else if (action === 'control') {
        // 以背贴实际进入的模式为准：等主动上报或补查 0x07，最多约 6 秒。
        const target = [0, 1, 2, 1][id];
        state.switching = target;
        state.busy = t(['正在停止录音', '正在开始录音', '正在暂停', '正在继续录音'][id]);
        draw();
        try {
          const result = await current.command(0x80, [id], 4000);
          const code = result?.length >= 2 && result[0] === id ? result[1] : null;
          if (link !== current) return;
          if ([0, 254, 255].includes(code)) {
            state.error = t({0: '背贴未执行操作，请重试', 254: '背贴电量不足，请充电后再录音', 255: '背贴存储已满，请先下载并清理录音'}[code]);
          } else {
            for (let tries = 0; state.status?.mode !== target && tries < 8; tries++) {
              await new Promise(resolve => setTimeout(resolve, tries ? 700 : 300));
              await current.status();
              if (link !== current) return;
            }
            state.error = state.status?.mode === target ? '' : t('背贴还没切换到新状态，请看背贴指示灯或刷新状态');
            if (id === 0 && state.status?.mode === 0) await list(current);
          }
        } finally {
          state.switching = null;
        }
      }
    } catch (error) {
      if (current !== link) return;
      if (!link && error.name === 'NotFoundError') return;
      disconnect(t('操作中断，请检查蓝牙权限、背贴电量和距离后重新连接。'));
    } finally {
      if (current === link) {
        state.busy = '';
        draw();
      }
    }
  }
  restore();
  return draw;
}

function penFrame(code, data) {
  const frame = Uint8Array.of(0x5a, data.length + 3, code, ...data, 0, 0);
  let crc = 0xffff;
  for (let i = 1; i < frame.length - 2; i++) {
    crc ^= frame[i];
    for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ (crc & 1 ? 0xa001 : 0);
  }
  new DataView(frame.buffer).setUint16(frame.length - 2, crc, true);
  return frame;
}

class PenConnection {
  constructor(device, onStatus, onDisconnect) {
    this.device = device;
    this.onStatus = onStatus;
    this.onDisconnect = onDisconnect;
    this.listeners = [];
  }

  async connect() {
    this.device.addEventListener('gattserverdisconnected', this.onDisconnect);
    const server = await this.device.gatt.connect();
    if (this.closed) {
      server.disconnect();
      throw Error('连接已取消');
    }
    this.primary = await this.subscribe(server, 0xfff0);
    try {
      this.secondary = await this.subscribe(server, 0xffe0);
    } catch (error) {
      if (error.name !== 'NotFoundError') throw error;
    }
  }

  async subscribe(server, id) {
    const service = await server.getPrimaryService(id);
    const tx = await service.getCharacteristic(id + 1);
    const rx = await service.getCharacteristic(id + 2);
    const notify = event => {
      const view = event.target.value;
      const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
      // 列表和音频数据包以 FF 开头；文档说走 FFF2，真机 1.2.5 的音频走 FFE2，两路都收。
      if (bytes[0] === 255) return this.packet?.(bytes);
      if (bytes.length < 5 || bytes.length > 242 || bytes[0] !== 0x5a || bytes[1] !== bytes.length - 2) return;
      const code = bytes[2];
      const data = bytes.slice(3, -2);
      const frame = penFrame(code, data);
      if (bytes.at(-2) !== frame.at(-2) || bytes.at(-1) !== frame.at(-1)) return;
      // 真机文件名长于文档预留，录音中帧可能超过 32 字节；只校验模式和时长所需的前 4 字节。
      if (code === 7 && data[0] <= 2 && data.length >= 4) {
        this.onStatus({mode: data[0], source: data[1], seconds: data[2] * 256 + data[3], at: Date.now()});
      }
      this.reply?.(code, data);
    };
    if (this.closed) throw Error('连接已取消');
    rx.addEventListener('characteristicvaluechanged', notify);
    this.listeners.push([rx, notify]);
    await rx.startNotifications();
    return tx;
  }

  close() {
    this.closed = true;
    this.cancel?.();
    for (const [rx, notify] of this.listeners) rx.removeEventListener('characteristicvaluechanged', notify);
    this.device.removeEventListener('gattserverdisconnected', this.onDisconnect);
    this.device.gatt.disconnect();
  }

  async write(code, data) {
    if (this.closed) throw Error('连接已断开');
    const tx = [0x80, 0x87].includes(code) && this.secondary || this.primary;
    await tx.writeValueWithoutResponse(penFrame(code, data));
  }

  async status() {
    const data = await this.command(7);
    return data && data[0] <= 2 && data.length >= 4 ? data : null;
  }

  command(code, data = [], wait = 2200) {
    return this.receive(code, data, null, () => null, wait);
  }

  get idle() { return !this.pending; }

  // 业务应答只有一个等待槽，命令排队串行执行；传输期间整段占用。
  receive(code, data, append, finish, wait = 2200) {
    this.pending = (this.pending || 0) + 1;
    const run = (this.queue || Promise.resolve()).then(() => this.exchange(code, data, append, finish, wait));
    this.queue = run.catch(() => {});
    return run.finally(() => { this.pending--; });
  }

  async exchange(code, data, append, finish, wait) {
    let timer;
    let deadline;
    const response = new Promise((resolve, reject) => {
      this.cancel = () => reject(Error('连接中断'));
      if (!append) {
        this.reply = (id, bytes) => { if (id === code) resolve(bytes); };
        timer = setTimeout(() => resolve(null), wait);
        return;
      }
      const timeout = () => {
        try { resolve(finish()); } catch (error) { reject(error); }
      };
      if (finish) deadline = setTimeout(this.cancel, 30000);
      // 背贴收到 0x84 后要先打开文件，首包可能晚于 5 秒到达。
      timer = setTimeout(finish ? timeout : this.cancel, finish ? 4000 : 15000);
      this.packet = bytes => {
        clearTimeout(timer);
        try {
          const result = append(bytes);
          if (result !== undefined) resolve(result);
          else timer = setTimeout(finish ? timeout : this.cancel, finish ? 1500 : 5500);
        } catch (error) { reject(error); }
      };
    });
    try {
      const [, result] = await Promise.all([this.write(code, data), response]);
      return result;
    } finally {
      clearTimeout(timer);
      clearTimeout(deadline);
      this.cancel = this.reply = this.packet = null;
    }
  }
}
