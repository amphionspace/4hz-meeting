'use strict';

// Web Bluetooth 串行收发，每次连接独占通知和等待中的请求。
function setupBluetooth(root, importFile) {
  const render = mountDevicePage(root, perform);
  const bluetooth = navigator.bluetooth;
  if (!bluetooth?.requestDevice) {
    return () => render({unsupported: true, help: window.isSecureContext
      ? '此浏览器不支持蓝牙连接。可使用安卓应用，或在电脑上用 Chrome 打开。'
      : '蓝牙连接需要 HTTPS 或本机地址。'});
  }

  const formats = ['MP3', 'WAV', 'OPUSv1', 'OPUSv2'];
  const state = {importLabel: '导入会议', help: '唤醒背贴，在浏览器中选择对应的 AI PEN 设备。'};
  const known = new Map();
  let link = null;
  let file = null;
  function draw() {
    state.known = [...known.values()].map(d => ({id: d.id, label: d.name || '录音背贴'}));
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

  function disconnect(message = '') {
    const old = link;
    link = null;
    old?.close();
    Object.assign(state, {device: null, status: null, usb: null, files: null, info: '', busy: '',
      connected: false, progress: null, error: message});
    draw();
  }

  async function open(device) {
    const current = new PenConnection(device, status => {
      if (link !== current) return;
      state.status = status;
      draw();
    }, () => {
      if (link === current) disconnect('连接已断开，请唤醒背贴后重连。');
    });
    link = current;
    state.device = device.name || '录音背贴';
    state.busy = '正在连接背贴';
    draw();
    await current.connect();
    await refresh(current);
    state.connected = true;
    await syncClock(current);
    known.set(device.id, device);
    persist();
    if (!state.status.mode) await list(current);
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
    state.busy = '正在读取录音列表';
    draw();
    const chunks = [];
    let count = null;
    let length = 0;
    const invalid = '录音列表接收不完整，请重新读取';
    function finish() {
      if (count == null) throw Error(invalid);
      const data = new Uint8Array(length);
      let offset = 0;
      for (const chunk of chunks) {
        data.set(chunk, offset);
        offset += chunk.length;
      }
      const view = new DataView(data.buffer);
      const files = [];
      offset = 0;
      while (offset < length) {
        const size = data[offset++];
        if (!size || offset + size + 16 > length) throw Error(invalid);
        const name = String.fromCharCode(...data.subarray(offset, offset + size));
        if (!/^[ -~]+$/.test(name)) throw Error(invalid);
        offset += size;
        files.push({name, format: formats[data[offset]] || '未知格式',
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
        const trailer = bytes[1] * 256 + bytes[2] === bytes.length - 3;
        if (!trailer && (bytes[1] !== 3 || bytes[2] !== 0x55)) throw Error(invalid);
        const end = bytes.length - (trailer ? 2 : 0);
        if (first) {
          if (type !== 0x13 || end < 6) throw Error(invalid);
          count = bytes[4] * 256 + bytes[5];
        } else if (![0x1d, 0x2d].includes(type) || end < 4) throw Error(invalid);
        const chunk = bytes.slice(first ? 6 : 4, end);
        length += chunk.length;
        if (length > count * 272) throw Error(invalid);
        chunks.push(chunk);
        if (type === 0x2d) return finish();
      }, finish);
      if (current === link) state.files = files;
    } catch (error) {
      if (error.message !== invalid) throw error;
      if (current === link) state.error = invalid;
    }
  }

  async function fetchRecording(current, item) {
    if (!item?.size || item.name.length > 233) {
      state.error = '录音为空或文件名过长，请换一条录音';
      return;
    }
    const request = [...new TextEncoder().encode(item.name), 0, 0, 0, 0];
    const parts = [];
    let size = 0;
    let percent = -1;
    state.progress = 0;
    state.busy = '正在下载录音';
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
    state.busy = '正在确认同步结果';
    draw();
    const wifi = await current.command(0x87, [0]);
    await current.write(0xb1, [1]);
    if (link !== current) return;
    if (wifi?.[0] !== 0 || wifi[1] !== 1) state.error = '文件已下载，背贴未确认关闭热点';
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
    state.busy = action === 'scan' ? '请在浏览器中选择背贴' : '正在等待背贴确认';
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
        if (state.usb !== on) state.error = '背贴未确认 USB 设置，请刷新状态后重试';
      }
      else if (action === 'fetch') await fetchRecording(current, state.files.find(f => f.name === id));
      else if (action === 'control') {
        const result = await current.command(0x80, [id]);
        await current.status();
        if (link !== current) return;
        if (result?.length !== 15 || result[0] !== id || result[1] !== 1) {
          state.error = ({254: '背贴电量不足', 255: '背贴存储已满'})[result?.[1]] || '未收到操作确认，请核对录音状态';
        } else if (id === 0 && !state.status.mode) await list(current);
      }
    } catch (error) {
      if (current !== link) return;
      if (!link && error.name === 'NotFoundError') return;
      disconnect('操作中断，请检查蓝牙权限、背贴电量和距离后重新连接。');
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
      if (bytes[0] === 255 && id === 0xfff0) return this.packet?.(bytes);
      if (bytes.length < 5 || bytes.length > 242 || bytes[0] !== 0x5a || bytes[1] !== bytes.length - 2) return;
      const code = bytes[2];
      const data = bytes.slice(3, -2);
      const frame = penFrame(code, data);
      if (bytes.at(-2) !== frame.at(-2) || bytes.at(-1) !== frame.at(-1)) return;
      if (code === 7 && data[0] <= 2 && data.length === (data[0] ? 32 : 5)) {
        this.onStatus({mode: data[0], source: data[1], seconds: data[2] * 256 + data[3]});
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
    if (!data || data[0] > 2 || data.length !== (data[0] ? 32 : 5)) throw Error('未获取录音状态');
  }

  command(code, data = []) {
    return this.receive(code, data, null, () => null);
  }

  async receive(code, data, append, finish) {
    let timer;
    let deadline;
    const response = new Promise((resolve, reject) => {
      this.cancel = () => reject(Error('连接中断'));
      if (!append) {
        this.reply = (id, bytes) => { if (id === code) resolve(bytes); };
        timer = setTimeout(() => resolve(null), 2200);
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
