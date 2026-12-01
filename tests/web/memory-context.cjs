// Run with: node tests/memory-context.cjs （纯函数，不需要浏览器）
const assert=require('node:assert/strict');
const ctx=require('../../web/memory/memory-context.js');
const now=new Date(2026,10,12,18,40).getTime(),yesterday=new Date(2026,10,11,19,5).getTime();
assert.equal(ctx.dayLabel(now,now),'今天（11月12日 周四）');
assert.equal(ctx.when(yesterday,now),'昨天（11月11日 周三） 19:05');
assert.equal(ctx.dayLabel(new Date(2026,10,9,9).getTime(),now),'3天前（11月9日 周一）');
assert.equal(ctx.dayLabel(new Date(2025,10,9,9).getTime(),now),'2025年11月9日 周日');
const dinner={id:'d',name:'晚饭聊天',created:yesterday,transcript:'我晚上就吃点水果就好了 什么都想吃',segments:[{text:'我晚上就吃点水果就好了',speaker:'1',speakerName:'赵六',at:0},{text:'什么都想吃',speaker:'2',speakerName:'孙七',at:60}]};
const meeting={id:'m',name:'项目会议',created:now-3600000,transcript:'会议决定下周发布。'};
const items=[dinner,meeting];
// 问现在或以后的打算：不带旧资料。
assert.equal(ctx.plan('我晚上想吃啥',now).ahead,true);
assert.deepEqual(ctx.recall(items,'我晚上想吃啥',{now}),[]);
assert.deepEqual(ctx.recall(items,'你好呀。',{now}),[]);
// 问过去：按时间范围筛，每句带时刻和名字，来源写明「昨天」。
const past=ctx.recall(items,'我昨天说晚上吃什么',{now});
assert.equal(past.length,1);
assert.match(past[0].source,/^晚饭聊天 · 昨天（11月11日 周三） 19:05$/);
assert.match(past[0].text,/开始于昨天（11月11日 周三） 19:05/);
assert.match(past[0].text,/\[19:05\] 赵六：我晚上就吃点水果就好了/);
assert.match(past[0].text,/\[19:06\] 孙七：什么都想吃/);
// 普通问题照常按关键词检索。
const found=ctx.recall(items,'会议决定了什么？',{now});
assert.ok(found[0].text.includes('会议决定下周发布'));assert.match(found[0].source,/今天/);
// 所问时间里没有记录时，明确告诉模型。
assert.match(ctx.recall(items,'前天开会说了什么',{now})[0].text,/前天没有找到相关的录音或对话记录/);
// 对话历史：超过 10 分钟的用户发言标上时间，近的不标。
const turns=ctx.history([{role:'user',content:'早上吃了什么',at:now-3*3600000},{role:'assistant',content:'包子',at:now-3*3600000},{role:'user',content:'好的',at:now-60000}],now);
assert.equal(turns[0].content,'[今天（11月12日 周四） 15:40] 早上吃了什么');assert.equal(turns[1].content,'包子');assert.equal(turns[2].content,'好的');
assert.deepEqual(Object.keys(turns[0]).sort(),['content','role']);
console.log('PASS: memory context dates, gating, ranges, speaker lines and history labels');
