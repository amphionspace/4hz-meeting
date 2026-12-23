'use strict';
(() => {
  const byId = id => document.getElementById(id);
  const panel = byId('recordSpeakers'), toggle = byId('recordSpeakersToggle');
  const filters = byId('recordSpeakerFilters'), cards = byId('recordSpeakerCards');
  const count = byId('recordWordCount');
  let active = false, showingSummary = false, showText, signature = '';
  let panelWasOpen = false;
  const summaryTab = '__summary__', summaryPanel = byId('liveSummary');
  let summaryStarted = false;
  const COLORS = ['#1764d8', '#c85100', '#c72238', '#007e56', '#8e35bf', '#007e9b', '#bd275f', '#756000'];
  function color(key) { const id=String(key||'').replace(/^(?:speaker|target):/,''), ordinal=id.match(/^(?:S-|TS-)?(\d+)$/i); let index=ordinal?Math.max(0,Number(ordinal[1])-1):0; if(!ordinal)for(const char of id)index=(index*31+char.charCodeAt(0))>>>0; return COLORS[index%COLORS.length]; }

  const columns = byId('recordSpeakerColumns'), pagination = byId('targetViewPagination');
  const previous = byId('targetViewPrevious'), next = byId('targetViewNext');
  const columnsSetting = byId('targetColumnsPerRow');
  const selectedSpeakers = new Set();
  const targetViewPageRows = 2, targetColumnMinWidth = 240;
  let targetColumnsPerRow = 3, targetViewPage = 0, revealSpeaker, lastMeeting, renameSpeaker;
  try {
    const stored = localStorage.getItem('fourhz-target-columns');
    if ([...columnsSetting.options].some(option => option.value === stored)) targetColumnsPerRow = Number(stored);
  } catch (_) {}
  columnsSetting.value = String(targetColumnsPerRow);
  // 说话人分栏的「每行几列」放在正文顶部按钮行的右上角，录音时随时调整；和设置 → 显示里的同一项双向同步。
  const quickColumns = document.createElement('label'), quickSelect = document.createElement('select');
  quickColumns.className = 'target-columns-quick';
  quickColumns.title = t('说话人分栏每行最多显示几列');
  quickSelect.setAttribute('aria-label', t('说话人分栏每行列数'));
  // 布局：「全部正文」或「分栏 · 每行 N 列」。选分栏就把所有说话人按这个列数分栏显示（之后新出现的说话人自动加入）。
  let columnsAll = false;
  quickSelect.append(new Option(t('全部正文'), ''));
  for (const option of columnsSetting.options) quickSelect.append(new Option(t('分栏 · 每行 {n} 列', {n: option.value}), option.value));
  quickSelect.value = '';
  quickSelect.onchange = () => {
    const hadColumns = selectedSpeakers.size > 0;
    showingSummary = false;
    if (!quickSelect.value) { columnsAll = false; selectedSpeakers.clear(); }
    else {
      columnsSetting.value = quickSelect.value; columnsSetting.dispatchEvent(new Event('change'));
      columnsAll = true;
      for (const speaker of speakers) selectedSpeakers.add(speaker.id);
    }
    if (!hadColumns && selectedSpeakers.size) { panelWasOpen = !panel.hidden; openPanel(false); }
    else if (hadColumns && !selectedSpeakers.size) openPanel(panelWasOpen);
    showText?.();
  };
  quickColumns.append(t('布局'), quickSelect);

  function updateColumn(column, speaker, parts) {
    const heading = column.firstElementChild;
    const [name, count, actions] = heading.children;
    const [rename, remove] = actions.children;
    rename.onclick = () => renameSpeaker(speaker.id, speaker.name);
    remove.onclick = () => removeSpeaker(speaker.id, speaker.name);
    rename.setAttribute('aria-label', t('修改{name}的名称', {name: speaker.name}));
    remove.setAttribute('aria-label', t('移除{name}', {name: speaker.name}));
    const badge = heading.nextElementSibling, body = column.lastElementChild;
    if (name.textContent !== speaker.name) name.textContent = speaker.name;
    name.setAttribute('aria-label', t('修改{name}的名称', {name: speaker.name}));
    name.onclick = () => renameSpeaker(speaker.id, speaker.name);
    badge.textContent = speaker.ready || speaker.audio ? t('目标说话人已确认') : t('采集中');
    const words = countCharacters(parts);
    count.textContent = t('{n} 字', {n: words.toLocaleString('zh-CN')});
    const paragraphs = liveParagraphs(parts).map(part => part.text);
    if (!paragraphs.length) paragraphs.push(t('等待该说话人的转写。'));
    const signature = JSON.stringify(paragraphs);
    const follow = !(body.manualUntil > performance.now());
    // 内容没变也可能刚换了布局（列数、窗口大小）：没在手动翻看时仍停在最新。
    if (body.dataset.content === signature) { if (follow) scrollToLatest(body); return; }
    const top = body.scrollTop;
    body.replaceChildren(...paragraphs.map(text => {
      const paragraph = document.createElement('p');
      paragraph.className = 'target-segment';
      paragraph.textContent = text;
      return paragraph;
    }));
    body.dataset.content = signature;
    if (follow) scrollToLatest(body);
    else if (body.scrollTop !== top) { body.autoScrolling = true; body.scrollTop = top; }
  }
  function scrollToLatest(body) {
    const bottom = body.scrollHeight - body.clientHeight;
    if (Math.abs(body.scrollTop - bottom) < 1) return;
    body.autoScrolling = true;
    body.scrollTop = bottom;
  }

  function makeColumn(id) {
    const column = document.createElement('section'), heading = document.createElement('h3');
    const name = document.createElement('button'), count = document.createElement('span');
    // 分栏时右侧「说话人」面板会收起，改名、移除直接放在每一栏的标题上。
    const actions = document.createElement('span'), rename = document.createElement('button'), remove = document.createElement('button');
    actions.className = 'target-column-actions';
    rename.type = 'button'; rename.className = 'target-column-action'; rename.textContent = t('改名');
    remove.type = 'button'; remove.className = 'target-column-action is-remove'; remove.textContent = t('移除');
    actions.append(rename, remove);
    const badge = document.createElement('p'), body = document.createElement('div');
    column.className = 'target-column speaker-colored';
    column.dataset.label = id;
    column.style.setProperty('--speaker-tint', color(id));
    name.type = 'button';
    name.className = 'target-rename';
    count.className = 'target-character-count';
    badge.className = 'target-verification';
    body.className = 'target-column-body';
    body.tabIndex = 0;
    // 自动滚到最新；有人手动滚动后，停 3 秒再自动滚回最新（程序自己滚动不算手动）。
    body.addEventListener('scroll', () => {
      if (body.autoScrolling) { body.autoScrolling = false; return; }
      body.manualUntil = performance.now() + 3000;
      clearTimeout(body.resumeTimer);
      body.resumeTimer = setTimeout(() => scrollToLatest(body), 3000);
    });
    heading.append(name, count, actions);
    column.append(heading, badge, body);
    return column;
  }

  function renderColumns() {
    const selected = [...selectedSpeakers].map(id => speakers.find(speaker => speaker.id === id)).filter(Boolean);
    columns.hidden = !selected.length;
    if (!selected.length) {
      pagination.hidden = true;
      targetViewPage = 0;
      columns.replaceChildren();
      return;
    }

    const gap = parseFloat(getComputedStyle(columns).columnGap) || 0;
    const fittingColumns = columns.clientWidth
      ? Math.max(1, Math.floor((columns.clientWidth + gap) / (targetColumnMinWidth + gap))) : targetColumnsPerRow;
    const perRow = Math.min(targetColumnsPerRow, fittingColumns), perPage = perRow * targetViewPageRows;
    const pageCount = Math.ceil(selected.length / perPage);
    const revealIndex = selected.findIndex(speaker => speaker.id === revealSpeaker);
    if (revealIndex >= 0) targetViewPage = Math.floor(revealIndex / perPage);
    revealSpeaker = undefined;
    targetViewPage = Math.max(0, Math.min(targetViewPage, pageCount - 1));
    const visible = selected.slice(targetViewPage * perPage, (targetViewPage + 1) * perPage);
    columns.style.setProperty('--target-view-columns', Math.min(perRow, visible.length));
    pagination.hidden = pageCount === 1;
    const pageText = `${targetViewPage + 1} / ${pageCount}`;
    if (byId('targetViewPage').textContent !== pageText) byId('targetViewPage').textContent = pageText;
    previous.disabled = targetViewPage === 0;
    next.disabled = targetViewPage + 1 === pageCount;

    const parts = lastMeeting?.captionSegments() || [];
    for (const existing of [...columns.children]) {
      if (!visible.some(speaker => speaker.id === existing.dataset.label)) existing.remove();
    }
    visible.forEach((speaker, index) => {
      const column = [...columns.children].find(child => child.dataset.label === speaker.id) || makeColumn(speaker.id);
      if (columns.children[index] !== column) columns.insertBefore(column, columns.children[index] || null);
      updateColumn(column, speaker, parts.filter(part => part.speaker === speaker.id && (part.final !== false || window.showInterimInMain?.())));  // 分栏和正文一致：按「正文显示识别中的话」开关
    });
  }

  function countCharacters(parts) {
    return parts.reduce((total, part) =>
      total + (part.text?.normalize('NFC').match(/[\p{L}\p{N}]/gu)?.length || 0), 0);
  }

  columnsSetting.onchange = () => {
    targetColumnsPerRow = Number(columnsSetting.value);
    if (columnsAll) quickSelect.value = columnsSetting.value;
    try { localStorage.setItem('fourhz-target-columns', columnsSetting.value); } catch (_) {}
    targetViewPage = 0;
    if (selectedSpeakers.size) renderColumns();
  };
  previous.onclick = () => { targetViewPage--; renderColumns(); };
  next.onclick = () => { targetViewPage++; renderColumns(); };
  let columnWidth = 0;
  new ResizeObserver(([entry]) => {
    const width = entry.contentRect.width;
    if (width && width !== columnWidth && selectedSpeakers.size) {
      columnWidth = width;
      renderColumns();
    }
  }).observe(columns);

  function openPanel(open) {
    panel.hidden = !open;
    toggle.setAttribute('aria-expanded', String(open));
    if (open) renderCards();
  }
  toggle.onclick = () => openPanel(panel.hidden);
  byId('recordSpeakersClose').onclick = () => { openPanel(false); toggle.focus(); };

  let speakers = [];
  // 本场手动移除的说话人（短编号）：说话人面板、正文和分栏里都不再出现。
  const removedSpeakers = new Set();
  async function removeSpeaker(id, name) {
    if (!await window.confirmAction(t('移除说话人「{name}」？', {name}), t('之后他说的话不显示、不保存；已经转写的文字保留。\n可在说话人面板的「已移除」里加回。'), t('移除'))) return;
    removedSpeakers.add(String(id));
    const person = lastMeeting?.roster.find(item => lastMeeting.short(item.id) === String(id));
    if (person) lastMeeting.removeSpeaker(person.id);
    speakers = speakers.filter(speaker => speaker.id !== String(id));
    signature = '';
    renderCards();
    showText?.();
  }
  // 「已移除」列表里的人（会议里的完整编号 + 页面上的短编号）。
  const removedEntry = id => lastMeeting?.removedList?.().find(entry => entry.label === String(id));
  async function restoreSpeaker(id, name) {
    const entry = removedEntry(id);
    if (!entry) return;
    const result = await lastMeeting.restoreSpeaker(entry.id);
    if (!result?.ok) {
      byId('recordRemovedStatus').textContent = result?.full
        ? t('人数已满，「{name}」加不回来：先移除一位，或在设置里调高「说话人人数上限」。', {name}) : t('「{name}」暂时加不回来，请稍后再试。', {name});
      return;
    }
    byId('recordRemovedStatus').textContent = '';
    removedSpeakers.delete(String(id));
    signature = '';
    renderCards();
    showText?.();
  }
  async function purgeSpeaker(id, name) {
    if (!removedEntry(id) || !await window.confirmAction(t('彻底移除「{name}」？', {name}), t('到现在为止他说的话都删掉、不保存，名单、正文、分栏里都不再有他。\n他之后再开口，会当作新出现的人重新加进来。'), t('彻底移除'))) return;
    const entry = removedEntry(id);
    if (!entry) return;
    lastMeeting.purgeSpeaker(entry.id);
    removedSpeakers.delete(String(id));  // 不再挡着：他之后再开口，名单、分栏里都会重新出现
    byId('recordRemovedStatus').textContent = '';
    signature = '';
    renderCards();
    showText?.();
  }
  // 合并面板：卡片里一行「合并到 [选人] 合并 取消」；确认后 from 并进选中的人（留选中那位的名字和注册音频，两边的话都归他）。
  function openMerge(card, id, name) {
    card.querySelector('.discovery-merge')?.remove();
    const others = speakers.filter(speaker => speaker.id !== id);
    if (!others.length) return;
    const row = document.createElement('div');
    row.className = 'discovery-merge';
    const label = document.createElement('label');
    label.textContent = t('合并到');
    const pick = document.createElement('select');
    pick.setAttribute('aria-label', t('把{name}合并到', {name}));
    pick.append(...others.map(speaker => new Option(speaker.name, speaker.id)));
    label.append(pick);
    const ok = document.createElement('button');
    ok.type = 'button'; ok.className = 'discovery-merge-ok'; ok.textContent = t('合并');
    const cancel = document.createElement('button');
    cancel.type = 'button'; cancel.textContent = t('取消');
    cancel.onclick = () => row.remove();
    ok.onclick = async () => {
      const target = others.find(speaker => speaker.id === pick.value);
      if (!target || !await window.confirmAction(t('把「{name}」合并到「{target}」？', {name, target: target.name}), t('两个人的话都归到「{target}」，之后按一个人识别；名字用「{target}」。', {target: target.name}), t('合并'), false)) return;
      ok.disabled = true;
      const from = lastMeeting?.idOf?.(id), into = lastMeeting?.idOf?.(target.id);
      const result = from && into ? await lastMeeting.mergeSpeakers(from, into) : {ok: false};
      if (!result.ok) { ok.disabled = false; window.showMessage?.(result.reason || t('没有合并成功，请稍后再试。'), 'error'); return; }
      removedSpeakers.delete(String(id));
      selectedSpeakers.delete(String(id));
      signature = '';
      renderCards();
      showText?.();
      window.showMessage?.(t('已把「{name}」合并到「{target}」。', {name, target: target.name}));
    };
    row.append(label, ok, cancel);
    card.append(row);
    pick.focus();
  }
  function renderRemoved() {
    const list = lastMeeting?.removedList?.() || [], box = byId('recordRemovedSpeakers');
    box.hidden = !list.length;
    byId('recordRemovedCount').textContent = list.length ? `(${list.length})` : '';
    const key = JSON.stringify(list.map(({label, name, since}) => [label, name, since, window.speakerName({speaker: label, speakerName: name})]));
    if (box.dataset.signature === key) return;
    box.dataset.signature = key;
    byId('recordRemovedList').replaceChildren(...list.map(({label, name: serverName, since}) => {
      const name = window.speakerName({speaker: label, speakerName: serverName});
      const row = document.createElement('div');
      row.className = 'removed-row';
      row.style.setProperty('--speaker-tint', color(label));
      const title = document.createElement('span');
      title.className = 'removed-name'; title.textContent = name;
      // 移除后他还在说：写出来，免得以为他没说话；要恢复点「加回」。
      if (since) { const note = document.createElement('small'); note.className = 'removed-since'; note.textContent = t('又说了 {n} 句', {n: since}); title.append(note); }
      const restore = document.createElement('button');
      restore.type = 'button'; restore.textContent = t('加回'); restore.setAttribute('aria-label', t('加回{name}', {name}));
      restore.onclick = () => restoreSpeaker(label, name);
      const purge = document.createElement('button');
      purge.type = 'button'; purge.className = 'removed-purge'; purge.textContent = t('彻底移除'); purge.setAttribute('aria-label', t('彻底移除{name}', {name}));
      purge.onclick = () => purgeSpeaker(label, name);
      row.append(title, restore, purge);
      return row;
    }));
  }
  const sampleUrls = [];
  function clearSampleUrls() {
    samplePlayer.pause(); delete samplePlayer.dataset.speaker;  // 地址作废前先停，免得正在放的那段报错
    for (const url of sampleUrls.splice(0)) URL.revokeObjectURL(url);
  }
  const samplePlayer = new Audio();
  samplePlayer.preload = 'none';
  samplePlayer.onended = () => cards.querySelectorAll('.discovery-play').forEach(button => button.dispatchEvent(new Event('idle')));
  function renderCards() {
    renderRemoved();
    const sampleCount = speakers.filter(speaker => speaker.audio).length;
    byId('recordSpeakersStatus').textContent = speakers.length
      ? t('发现 {n} 个声音 · {m} 个样本已采集', {n: speakers.length, m: sampleCount})
      : t('等待说话人开口');
    const next = JSON.stringify(speakers.map(({id, name, audio, progress, ready, heard, autoNamed}) => [id, name, Boolean(audio), progress, ready, heard, autoNamed]));
    if (next === signature) return;
    signature = next;
    clearSampleUrls();
    cards.replaceChildren(...speakers.map(({id, name, audio, progress, ready}) => {
      const card = document.createElement('article');
      card.className = 'discovery-card';
      card.dataset.speaker = id;
      card.style.setProperty('--speaker-tint', color(id));
      const heading = document.createElement('header');
      heading.className = 'discovery-card-head';
      const avatar = document.createElement('span');
      avatar.className = 'discovery-avatar';
      avatar.textContent = t('说');
      // 名字本身可点：直接点名字改名。
      const title = document.createElement('button');
      title.type = 'button'; title.className = 'discovery-name'; title.textContent = name;
      title.title = t('点击修改名称');
      title.onclick = () => renameSpeaker?.(id, name);
      const status = document.createElement('span');
      status.className = 'discovery-state';
      status.textContent = audio || ready ? t('已注册') : t('采集中');
      const actions = document.createElement('span');
      actions.className = 'discovery-actions';
      const rename = document.createElement('button');
      rename.type = 'button'; rename.textContent = t('改名'); rename.setAttribute('aria-label', t('修改{name}的名称', {name}));
      rename.onclick = () => renameSpeaker?.(id, name);
      const remove = document.createElement('button');
      remove.type = 'button'; remove.textContent = t('移除'); remove.className = 'discovery-remove'; remove.setAttribute('aria-label', t('移除{name}', {name}));
      remove.onclick = () => removeSpeaker(id, name);
      // 合并：同一个人被分成了两个（或重连后被重新编号），选另一位，把这位并进去。
      const merge = document.createElement('button');
      merge.type = 'button'; merge.textContent = t('合并'); merge.setAttribute('aria-label', t('合并{name}', {name}));
      merge.hidden = speakers.length < 2;
      merge.onclick = () => openMerge(card, id, name);
      actions.append(rename, merge, remove);
      heading.append(avatar, title, status, actions);
      card.append(heading);
      if (audio) {
        const sample = document.createElement('div');
        sample.className = 'discovery-audio';
        const label = document.createElement('span');
        label.textContent = t('注册音频');
        const download = document.createElement('a');
        let bytes;
        try { bytes = Uint8Array.from(atob(audio), character => character.charCodeAt(0)); }
        catch { return card; }
        const source = URL.createObjectURL(new Blob([bytes], {type: 'audio/wav'}));
        sampleUrls.push(source);
        download.textContent = t('下载');
        download.href = source;
        download.download = t('注册音频') + '.wav';
        // 一行放下：自带的播放条占一整行，人一多面板里只看得到两三位。所有卡片共用一个播放器，同时只放一段。
        const play = document.createElement('button');
        play.type = 'button'; play.className = 'discovery-play';
        const idle = () => { play.textContent = t('▶ 试听'); play.setAttribute('aria-label', t('试听{name}的注册音频', {name})); };
        idle();
        play.onclick = () => {
          const playing = samplePlayer.dataset.speaker === id && !samplePlayer.paused;
          samplePlayer.pause();
          cards.querySelectorAll('.discovery-play').forEach(button => button.dispatchEvent(new Event('idle')));
          if (playing) return;
          samplePlayer.src = source; samplePlayer.dataset.speaker = id;
          samplePlayer.play().then(() => { play.textContent = t('■ 停止'); play.setAttribute('aria-label', t('停止播放{name}的注册音频', {name})); }).catch(idle);
        };
        play.addEventListener('idle', idle);
        sample.append(label, play, download);
        card.append(sample);
      }
      // 会上听到他的名字、已经自动换上：写明是听到的，可以「撤销」（认错了时一点就回到默认名，这一场不再自动改他）。
      const autoNamed = speakers.find(speaker => speaker.id === id)?.autoNamed;
      if (autoNamed && autoNamed === name) {
        const hint = document.createElement('div'), text = document.createElement('span'), undo = document.createElement('button');
        hint.className = 'discovery-heard';
        text.textContent = t('已按听到的改名为「{name}」', {name: autoNamed});
        undo.type = 'button'; undo.textContent = t('撤销'); undo.setAttribute('aria-label', t('撤销把名字自动改为{name}', {name: autoNamed}));
        undo.onclick = () => { lastMeeting?.undoAutoName?.(id); window.refreshSpeakerNames?.(); };
        hint.append(text, undo);
        card.append(hint);
      }
      // 会上听到他叫别的名字、没自动换上（关了自动改名、撤销过、或和别人重名）：给个「采用」。
      const heard = speakers.find(speaker => speaker.id === id)?.heard;
      if (heard && heard !== name && !speakers.some(speaker => speaker.name === heard)) {
        const hint = document.createElement('div'), text = document.createElement('span'), use = document.createElement('button');
        hint.className = 'discovery-heard';
        text.textContent = t('听到他叫「{name}」', {name: heard});
        use.type = 'button'; use.textContent = t('采用'); use.setAttribute('aria-label', t('把{name}改名为{heard}', {name, heard}));
        use.onclick = () => window.applySpeakerName?.(id, heard);
        hint.append(text, use);
        card.append(hint);
      }
      if (!ready && !audio && progress > 0) {
        const block = document.createElement('div'), meter = document.createElement('progress');
        const label = document.createElement('small');
        block.className = 'discovery-progress';
        meter.max = lastMeeting?.readySeconds ?? meetingReadySeconds.get();  // 注册门槛以服务端为准，不写死
        meter.value = Math.min(meter.max, progress);
        label.textContent = t('已采集 {n} / {max} 秒', {n: meter.value.toFixed(1), max: meter.max});
        block.append(meter, label);
        card.append(block);
      }
      return card;
    }));
  }

  window.recordingView = {
    color,
    discovered: () => speakers,
    isRemoved: id => removedSpeakers.has(String(id)),
    removedSpeakers: () => [...removedSpeakers],
    start(meeting, render, rename) {
      active = Boolean(meeting);
      removedSpeakers.clear();
      showText = render;
      renameSpeaker = rename;
      toggle.hidden = !active;
      // 手机上默认收起：面板会盖住说话内容，需要时点「说话人」打开。
      openPanel(active && window.fourhzProfile?.client !== 'mobile');
    },
    update(segments, meeting) {
      if (!active) return;
      lastMeeting = meeting;
      // 重连前认出的人也留在名单里（重连时当前会话的名单会清空、重新攒），名单、分栏不会突然少人；同一个人被重新编号时可以「合并」。
      const people = [...(meeting?.pastRoster || []).filter(past => !(meeting.roster || []).some(person => person.id === past.id)), ...(meeting?.roster || [])];
      const roster = new Map(people.filter(person => !removedSpeakers.has(meeting.short(person.id))).map(person => {
        const id = meeting.short(person.id);
        return [id, {id, name: window.speakerName({
          speaker: id, speakerName: meeting.name(person.id)
        }), heard: meeting.suggestedName?.(person.id) || '', autoNamed: meeting.autoNamedName?.(person.id) || '', audio: meeting.enrollments.get(person.id)?.audio, progress: Number(person.progress) || 0, ready: Boolean(person.enrolled)}];
      }));
      for (const part of segments) {
        // 已经有归到他名下的话：确认是一个人（还在采集声音、没有话的候选不算）。
        if (part.speaker && part.text && roster.has(part.speaker)) roster.get(part.speaker).speaking = true;
        if (part.speaker && !roster.has(part.speaker) && !removedSpeakers.has(String(part.speaker))) {
          roster.set(part.speaker, {id: part.speaker, name: window.speakerName(part), ready: true});  // 已经有归到他名下的话，算确认的人
        }
      }
      speakers = [...roster.values()];
      const hadColumns = selectedSpeakers.size > 0;
      if (columnsAll) for (const id of roster.keys()) selectedSpeakers.add(id);  // 「分栏」布局：新说话人自动加入
      for (const id of selectedSpeakers) if (!roster.has(id)) selectedSpeakers.delete(id);
      if (hadColumns && !selectedSpeakers.size) openPanel(panelWasOpen);
      const showingColumns = selectedSpeakers.size > 0;
      summaryPanel.hidden = !showingSummary;
      byId('liveText').hidden = showingSummary || showingColumns;
      // 多人会议里不分人的普通识别原文（raw）只给人看，实时总结和字数只算分人的结果，和保存的记录一致。
      const attributed = segments.filter(part => !part.raw);
      if (summaryStarted) window.liveSummary.update(attributed);
      byId('recordSpeakerCount').textContent = speakers.length;
      if (!panel.hidden) renderCards();

      const words = countCharacters(attributed);
      count.hidden = showingSummary || showingColumns || !words;
      count.textContent = t('共 {n} 字（不含标点）', {n: words.toLocaleString('zh-CN')});
      renderColumns();
      filters.hidden = false;
      const options = [{id: summaryTab, name: t('✦ AI 实时总结')}, {id: '', name: t('全部正文')}, ...speakers];
      const filterSignature = JSON.stringify([showingSummary, [...selectedSpeakers], options.map(({id, name}) => [id, name])]);
      if (filters.dataset.signature === filterSignature) return;
      filters.dataset.signature = filterSignature;
      filters.replaceChildren(...options.map(({id, name}) => {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = name;
        button.dataset.value = id;
        const pressed = id===summaryTab ? showingSummary : id ? selectedSpeakers.has(id) : !showingSummary&&!showingColumns;
        button.setAttribute('aria-pressed', String(pressed));
        if (id && id !== summaryTab) {
          button.className = 'speaker-colored';
          button.style.setProperty('--speaker-tint', color(id));
        }
        if (id === summaryTab) {
          button.className = 'live-summary-tab';
          button.setAttribute('aria-controls', 'liveSummary');
        }
        button.onclick = () => {
          const hadColumns = selectedSpeakers.size > 0;
          columnsAll = false; quickSelect.value = '';  // 手动点选说话人时回到自选，布局显示「全部正文」
          showingSummary = id === summaryTab;
          if (showingSummary || !id) selectedSpeakers.clear();
          else if (selectedSpeakers.has(id)) selectedSpeakers.delete(id);
          else {
            selectedSpeakers.add(id);
            revealSpeaker = id;
          }
          if (!hadColumns && selectedSpeakers.size) {
            panelWasOpen = !panel.hidden;
            openPanel(false);
          } else if (hadColumns && !selectedSpeakers.size) openPanel(panelWasOpen);
          if (showingSummary && !summaryStarted) {
            summaryStarted = true;
            window.liveSummary.start();
          }
          showText();
          [...filters.children].find(child => child.dataset.value === id)?.focus();
        };
        return button;
      }), quickColumns);
    },
    stop() {
      active = false;
      window.liveSummary.stop();
      summaryStarted = false;
      showingSummary = false;
      selectedSpeakers.clear();
      revealSpeaker = undefined;
      lastMeeting = null;
      renderColumns();
      speakers = [];
      signature = '';
      cards.replaceChildren();
      clearSampleUrls();
      filters.hidden = toggle.hidden = count.hidden = true;
      openPanel(false);
    }
  };
})();
