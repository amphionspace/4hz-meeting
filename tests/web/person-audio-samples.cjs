const assert = require('node:assert/strict');
const {chromium} = require('playwright');

function sample(seconds, marker) {
  const bytes = seconds * 32000;
  const wav = Buffer.alloc(44 + bytes, marker);
  wav.write('RIFF'); wav.writeUInt32LE(36 + bytes, 4); wav.write('WAVEfmt ', 8);
  wav.writeUInt32LE(16, 16); wav.writeUInt16LE(1, 20); wav.writeUInt16LE(1, 22);
  wav.writeUInt32LE(16000, 24); wav.writeUInt32LE(32000, 28);
  wav.writeUInt16LE(2, 32); wav.writeUInt16LE(16, 34);
  wav.write('data', 36); wav.writeUInt32LE(bytes, 40);
  return wav.toString('base64');
}

(async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH});
  try {
    const page = await browser.newPage();
    await page.goto(process.env.APP_URL);
    await page.waitForFunction(() => typeof database !== 'undefined' && database && window.peopleMemory);
    await page.evaluate(async samples => {
      const clips = samples.map(s => new Blob([Uint8Array.from(atob(s), c => c.charCodeAt(0))], {type:'audio/wav'}));
      const db = await request(indexedDB.open('fourhz-people'));
      const people = db.transaction('people', 'readwrite');
      people.objectStore('people').put({id:'sample-person', base:{name:'小林',audio:clips[0],speech:18,
        extra:[{audio:clips[1],speech:11,from:'项目讨论'}]}});
      await done(people); db.close();
      const tx = database.transaction('recordings', 'readwrite');
      tx.objectStore('recordings').put({id:'sample-meeting',name:'周会',created:1,audio:clips[2],transcript:'小林：下周见',
        segments:[{speaker:'1',text:'下周见'}],speakers:{'1':{personId:'sample-person',from:{audio:clips[2],speech:8}}}});
      await done(tx);
      await peopleMemory.rebuild(['sample-person']);
      await peopleMemory.open('sample-person');
    }, [sample(18,1),sample(11,2),sample(8,3)]);

    const list = page.locator('#personAudios');
    const row = source => list.locator('.person-audio-choice').filter({hasText:source});
    const summary = page.locator('#personAudioSummary');
    const verifyEnrollment = async (seconds,marker) => {
      const audio = await page.evaluate(async () => (await peopleMemory.knownSpeakers())[0]?.audio || '');
      const bytes = Buffer.from(audio,'base64');
      assert.equal(bytes.length,seconds ? 44+seconds*32000 : 0);
      if(seconds)assert.equal(bytes[44],marker);
    };
    assert.match(await summary.innerText(),/2 段，共 26 秒/);
    assert.match(await row('项目讨论').innerText(),/超过 30 秒/);
    await verifyEnrollment(26,1);
    if(process.env.SCREENSHOT)await list.locator('..').screenshot({path:process.env.SCREENSHOT});
    await page.setViewportSize({width:390,height:800});
    assert.ok(await list.evaluate(el=>el.scrollWidth<=el.clientWidth));
    await row('项目讨论').getByText('设为转写首选').click();
    await row('项目讨论').getByText('用于认人 · 转写首选').waitFor();
    await verifyEnrollment(19,2);

    const remove = async source => {
      await row(source).getByText('移除这段').click();
      await page.locator('#confirmButton').click();
      await row(source).waitFor({state:'detached'});
    };
    await row('项目讨论').getByText('移除这段').click();
    await page.locator('#confirmDialog').getByText('取消',{exact:true}).click();
    assert.equal(await list.locator('audio').count(),3);
    await remove('项目讨论');
    await verifyEnrollment(26,1);
    await remove('周会');
    await page.reload();
    await page.evaluate(async()=>{await peopleMemory.rebuild(['sample-person']);await peopleMemory.open('sample-person');});
    assert.equal(await list.locator('audio').count(),1);
    await verifyEnrollment(18,1);
    const record = await page.evaluate(async()=>{
      const r=(await records()).find(r=>r.id==='sample-meeting');
      return [r.audio.size,r.transcript,r.speakers['1'].personId];
    });
    assert.deepEqual(record,[44+8*32000,'小林：下周见','sample-person']);
    await remove('手动添加');
    await summary.getByText(/暂无声音样本/).waitFor();
    await verifyEnrollment(0);
    assert.equal(await page.locator('#personName').innerText(),'小林');
    console.log('sample priority, limit, cancellation, individual removal and recording preservation: passed');
  } finally {await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
