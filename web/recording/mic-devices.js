// 录音页底栏的麦克风选择：列出设备，选择只存本机，空为系统默认。
function createDevicePicker(kind, label, key) {
  return (() => {
  function saved(key) {
    try { return localStorage.getItem(key) || ''; } catch { return ''; }
  }
  function device() { return saved(key); }
  function remember(mic) {
    try {
      localStorage.setItem(key, mic.deviceId);
      localStorage.setItem(key + '-name', mic.deviceId ? mic.label : '');
    } catch {}
    window.dispatchEvent(new Event(key + '-selection'));
  }
  function mount(button, menu, select, report) {
    let revision = 0, known = [];
    const close = () => {
      revision++;
      menu.hidden = true;
      button.setAttribute('aria-expanded', 'false');
    };
    function refresh() {
      const id = device();
      const deviceLabel = known.some(d=>d.label) ? known.find(d=>d.deviceId===id)?.label : saved(key + '-name');
      // 录音中用的是「系统默认」时，括号里写出实际在用的那支麦克风（得让人看得到实际在用哪支）。
      const live = kind === 'audioinput' && !(id && deviceLabel) && window.recordingMicTrack?.()?.label;
      button.textContent = t('{label}：{device}', {label: t(label), device: id && deviceLabel || (live ? t('系统默认（{device}）', {device: live}) : t('系统默认'))});
      button.title = button.textContent;
    }
    async function devices(ask=false) {
      const media = navigator.mediaDevices;
      const enumerate = async () => (await media.enumerateDevices()).filter(d =>
        d.kind === kind && d.deviceId && d.deviceId !== 'default');
      let mics = await enumerate();
      if (ask && !mics.some(d => d.label)) {
        try {
          const probe = await media.getUserMedia(kind === 'audioinput' ? {audio:true} : {video:true});
          probe.getTracks().forEach(track => track.stop());
          mics = await enumerate();
        } catch { report(t('允许{label}权限后可显示设备名称。', {label: t(label)}), 'warn'); }
      }
      known = mics;
      refresh();
      return mics;
    }
    window.addEventListener('device-menu-open', event => { if (event.detail !== menu && !menu.hidden) close(); });
    button.onclick = async () => {
      if (!menu.hidden) { close(); return; }
      const request = ++revision;
      // 同一处只开一个设备菜单：打开这个时关掉别的。
      window.dispatchEvent(new CustomEvent('device-menu-open', {detail: menu}));
      try {
        const mics = await devices(true);
        if (request !== revision) return;
        const current = mics.some(d => d.deviceId === device()) ? device() : '';
        const options = [{deviceId:'', label:t('系统默认')}, ...mics.map((d,i) =>
          ({deviceId:d.deviceId, label:d.label || t(label) + ' ' + (i+1)}))];
        menu.replaceChildren(...options.map(mic => {
          const item = document.createElement('button');
          item.type = 'button';
          item.setAttribute('role','option');
          item.setAttribute('aria-selected', String(current === mic.deviceId));
          item.textContent = mic.label;
          item.onclick = async () => {
            close();
            button.disabled = true;
            try { await select(mic); refresh(); report(''); }
            catch (error) { report(error.message || t('{label}切换失败', {label: t(label)}), 'error'); }
            finally { button.disabled = false; button.focus(); }
          };
          return item;
        }));
        menu.hidden = false;
        button.setAttribute('aria-expanded','true');
        menu.querySelector('[aria-selected=true]')?.focus();
      } catch { report(t('无法读取{label}列表，请检查{label}权限。', {label: t(label)}), 'error'); }
    };
    document.addEventListener('click', event => {
      if (!event.target.closest('.mic-picker')) close();
    });
    document.addEventListener('keydown', event => {
      if (event.key === 'Escape' && !menu.hidden) { close(); button.focus(); }
    });
    window.addEventListener('storage', refresh);
    window.addEventListener(key + '-selection', refresh);
    navigator.mediaDevices?.addEventListener?.('devicechange', () => { close(); devices().catch(()=>{}); });
    refresh();
    devices().catch(()=>{});
    return close;
  }
  return {device, remember, mount};
  })();
}
const micDevices = createDevicePicker('audioinput', '麦克风', 'mic-device');
