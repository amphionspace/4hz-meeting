'use strict';
// 助手的记忆检索与资料组装：只做纯计算，不读写存储、不碰界面，便于单独测试。
// 调用方（people-memory.js）负责取数据和发请求。
// 做法参考 Letta（给模型当前时间、按日期范围检索）和 memobase（每条资料写成「[时间] 名字：内容」）。
(root => {
  const DAY = 86400000, WEEK = '日一二三四五六';
  const midnight = t => { const d = new Date(t); d.setHours(0, 0, 0, 0); return d.getTime(); };
  const clock = t => { const d = new Date(t); return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`; };

  // 「昨天（11月11日 周三）」：相对说法放前面，模型不用自己换算；7 天以上只写日期。
  function dayLabel(t, now = Date.now()) {
    const d = new Date(t), diff = Math.round((midnight(now) - midnight(t)) / DAY);
    const date = `${d.getFullYear() !== new Date(now).getFullYear() ? d.getFullYear() + '年' : ''}${d.getMonth() + 1}月${d.getDate()}日 周${WEEK[d.getDay()]}`;
    if (diff === 0) return `今天（${date}）`;
    if (diff === 1) return `昨天（${date}）`;
    if (diff === 2) return `前天（${date}）`;
    if (diff > 2 && diff < 7) return `${diff}天前（${date}）`;
    return date;
  }
  const when = (t, now = Date.now()) => `${dayLabel(t, now)} ${clock(t)}`;

  // 问题里的时间说法（今天、昨天、前两天、上周…）换成时间范围；没有则不限。
  function period(question, now = Date.now()) {
    const today = midnight(now), day = n => today - n * DAY, monday = (new Date(today).getDay() + 6) % 7;
    const n = question.match(/(?:前|最近|这|过去)\s*([一二两三四五六七八九十]|\d+)\s*天/);
    if (n) { const k = Number(n[1]) || { 一: 1, 二: 2, 两: 2, 三: 3, 四: 4, 五: 5, 六: 6, 七: 7, 八: 8, 九: 9, 十: 10 }[n[1]]; return { from: day(k), to: Infinity, label: `最近${k}天` }; }
    if (/今(?:天|日|晚|早|夜)/.test(question)) return { from: day(0), to: Infinity, label: '今天' };
    if (/昨天|昨晚/.test(question)) return { from: day(1), to: day(0), label: '昨天' };
    if (/前天/.test(question)) return { from: day(2), to: day(1), label: '前天' };
    if (/(?:前|这|最近)几天/.test(question)) return { from: day(7), to: Infinity, label: '最近几天' };
    if (/上周|上个?星期|上个?礼拜/.test(question)) return { from: day(monday + 7), to: day(monday), label: '上周' };
    if (/这周|本周|这个?星期|这个?礼拜/.test(question)) return { from: day(monday), to: Infinity, label: '这周' };
    return { from: 0, to: Infinity, label: '' };
  }

  // 检索判断：问过去的事才翻记忆；问现在或以后的打算（「我晚上想吃啥」）不带旧资料，
  // 免得把某天的临时计划当成现在的想法。打招呼也不检索。
  const GREETING = /^(?:(?:你好|您好|嗨|哈喽|hello|hi|hey|早上好|下午好|晚上好|早安|晚安|再见|谢谢|好的|好|嗯|喂|在吗|你在吗|你好吗|最近好吗)[呀啊哦呢嘛吗哇哈噢啦]*)+$/i;
  const PAST = /(记得|记忆|之前|以前|上次|刚才|刚刚|昨天|昨晚|前天|上周|上个?星期|上个?礼拜|上个?月|聊过|说过|提过|讲过|问过|告诉过|发生过|答应|承诺|说了|讲了|聊了|提了|提到|会上|会议|开会|录音|记录|什么事)/;
  const AHEAD = /(今晚|今天|明天|后天|待会|一会儿?|等会|等下|现在|马上|接下来|周末|下周|晚上|中午|早上|下午|晚饭|午饭|早饭)/;
  const WANT = /(想|要|该|打算|准备|吃|喝|去|做|穿|买|玩|推荐|建议)/;
  function plan(question, now = Date.now()) {
    const plain = question.trim().replace(/[\s\p{P}\p{S}]/gu, '');
    const past = PAST.test(question);
    return { greeting: GREETING.test(plain), past, ahead: !past && AHEAD.test(question) && WANT.test(question), range: period(question, now) };
  }

  // 分词：英文词和中文二字组。
  function terms(query) {
    const found = new Set(query.toLowerCase().match(/[a-z0-9_]{2,}/g) || []);
    const ignored = new Set(['什么', '怎么', '多少', '可以', '一下', '这个', '那个', '我们', '你们', '的是', '事情', '刚才', '之前']);
    for (const phrase of query.match(/[㐀-鿿]+/g) || []) for (let i = 0; i < phrase.length - 1; i++) { const term = phrase.slice(i, i + 2); if (!ignored.has(term)) found.add(term); }
    return [...found];
  }

  // 一条录音拆成逐句：有说话人就带名字，有句内偏移就带具体时刻。
  function lines(recording, nameOf = (_, s) => s.speakerName || '') {
    const segments = (recording.segments || []).filter(s => s?.text);
    if (!segments.length) return String(recording.transcript || '').split('\n').map(t => t.trim()).filter(Boolean).map(text => ({ text, at: null, name: '' }));
    return segments.map(s => ({ text: s.text, at: Number.isFinite(s.at) ? recording.created + s.at * 1000 : null, name: s.speaker ? nameOf(recording, s) : '' }));
  }
  const render = line => `${line.at != null ? `[${clock(line.at)}] ` : ''}${line.name ? line.name + '：' : ''}${line.text}`;

  // 组装一条资料：来源和正文开头都写明日期，正文逐句带名字。
  const LIMIT = 2400;
  function excerpt(recording, chosen, now = Date.now(), heading = '') {
    const title = String(recording.name || '录音').slice(0, 120), stamp = when(recording.created, now);
    const head = (heading || `「${title}」，开始于${stamp}`) + '：\n';
    let body = '';
    for (const line of chosen.map(render)) { if (body && head.length + body.length + line.length + 1 > LIMIT) break; body += (body ? '\n' : '') + line; }
    return { source: `${title} · ${stamp}`.slice(0, 200), text: (head + body).slice(0, LIMIT), id: recording.id };
  }

  // 通用检索：先按问题里的时间范围筛，再按关键词排序，同分时新的在前。
  function recall(items, question, { now = Date.now(), nameOf, limit = 6 } = {}) {
    const intent = plan(question, now);
    if (intent.greeting || intent.ahead) return [];
    const words = terms(question), range = intent.range;
    const pool = items.filter(x => typeof x.transcript === 'string' && x.transcript.trim() && x.created >= range.from && x.created < range.to);
    const ranked = pool.map(item => {
      const all = lines(item, nameOf), body = all.map(l => l.text.toLowerCase()), title = String(item.name || '录音').toLowerCase();
      let score = 0, first = -1;
      for (const term of words) { const at = body.findIndex(t => t.includes(term)); if (at >= 0) { score++; if (first < 0 || at < first) first = at; } if (title.includes(term)) score += 2; }
      return { item, all, score, first };
    }).sort((a, b) => b.score - a.score || b.item.created - a.item.created);
    const matched = ranked.filter(x => x.score > 0);
    const chosen = (matched.length ? matched : intent.past || range.label ? ranked : []).slice(0, limit);
    if (!chosen.length && range.label && intent.past) return [{ source: '记忆检索', text: `${range.label}没有找到相关的录音或对话记录。` }];
    return chosen.map(({ item, all, first }) => excerpt(item, all.slice(Math.max(0, first - 2)), now));
  }

  // 本次会话的对话历史：超过 10 分钟的用户发言标上时间，避免模型把它当成「刚才」。
  function history(turns, now = Date.now()) {
    return turns.map(t => ({ role: t.role, content: (t.role === 'user' && t.at && now - t.at > 600000 ? `[${when(t.at, now)}] ` : '') + t.content }))
      .map(t => ({ role: t.role, content: t.content.slice(0, 4000) }));
  }

  const api = { dayLabel, when, period, plan, terms, lines, render, excerpt, recall, history };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.memoryContext = api;
})(typeof window !== 'undefined' ? window : globalThis);
