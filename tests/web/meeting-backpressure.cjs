const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const vm=require('node:vm');
const sources=['transcriber.js','meeting-transcriber.js'].map(file=>readFileSync(require.resolve('../../web/transcription/'+file),'utf8'));
const Meeting=vm.runInThisContext([...sources,'MeetingTranscriber'].join('\n'));

(async()=>{
  const statuses=[],received=[],events=[];
  const meeting=new Meeting(()=>{},message=>statuses.push(message));
  // 发送走 capture → pump（与断线重连共用一条队列）：连着的会话、有音质监测、刚有过进展。
  meeting.active=true;meeting.connected=true;meeting.session='s1';meeting.progressAt=Date.now();
  meeting.quality={push(){}};meeting.polling=Promise.resolve();
  meeting.renderSuspects=()=>{};
  let release,busy=true;
  const first=new Promise(resolve=>{release=resolve;});
  meeting.request=async(action,body)=>{
    events.push(action);
    if(action!=='chunk')return;
    if(events.length===1)await first;
    if(busy){busy=false;throw Object.assign(Error('busy'),{code:'audio_backpressure'});}
    received.push(Buffer.from(body.audio,'base64'));
  };
  const frames=Array.from({length:35},(_,i)=>new Uint8Array(3200).fill(i));
  for(const frame of frames)meeting.capture(frame.buffer);
  assert.ok(statuses.some(text=>text.includes('补送')));
  release();const releasedAt=Date.now();
  assert.equal(await meeting.stop(),true);
  // 积压 3.5 秒音频按不超过实时 2 倍补发：至少要 1.5 秒左右（首块之后的 3.4 秒 ÷ 2，留些余量）。
  assert.ok(Date.now()-releasedAt>=1400,`catch-up too fast: ${Date.now()-releasedAt} ms`);
  assert.deepEqual(Buffer.concat(received),Buffer.concat(frames));
  assert.ok(received.every(frame=>frame.length<=32000));
  assert.equal(events.at(-1),'stop');
  console.log('PASS delayed upload, ordered retry, paced catch-up, and drain before stop');
})().catch(error=>{console.error(error);process.exitCode=1;});
