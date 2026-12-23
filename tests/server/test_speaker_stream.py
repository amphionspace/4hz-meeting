import queue
import base64
import io
import json
import unittest
import wave
from unittest.mock import patch
import speaker_stream

# 这些用例覆盖自建的 speaker-enroll 协议（非 realtime）；要测 realtime 的用例自己打开 REALTIME。
LEGACY = 'wss://speaker-enroll.example/v1/stream?sample_rate=16000'
speaker_stream.use(LEGACY)

class Socket:
    def __init__(self):
        self.sent = []
        self.events = [{'type':'ready'}]
    def __enter__(self): return self
    def __exit__(self, *args): pass
    def send(self, data):
        self.sent.append(data)
        if isinstance(data, str):
            self.events.extend([{'type':'transcript','text':'你好'}, {'type':'transcript_edit','text':'您好'}, {'type':'done'}])
    def recv(self, timeout):
        if self.events: return json.dumps(self.events.pop(0))
        raise TimeoutError()

class StreamTest(unittest.TestCase):
    @patch.object(speaker_stream, 'REALTIME', True)
    def test_solution_handshake_pcm_and_speaker_events(self):
        class SolutionSocket(Socket):
            def send(self, data):
                self.sent.append(data)
                if isinstance(data, str) and json.loads(data)['type'] == 'stop':
                    self.events.extend([
                        {'type': 'speakers', 'speakers': [{'id': 'a', 'enroll': {}, 'speech': 4}]},
                        {'type': 'enrollment', 'speaker_id': 'a', 'wav_b64': 'clip'},
                        {'type': 'transcript', 'segment_id': 1, 'final': False, 'text': '开会'},
                        {'type': 'transcript', 'segment_id': 1, 'speaker_id': 'a',
                         'enrollment_used': True, 'final': True, 'text': '开会'},
                        {'type': 'transcript', 'segment_id': 1, 'final': True, 'text': ''},
                        {'type': 'done'}
                    ])

        ws = SolutionSocket()
        session = speaker_stream.Session('test-key', lambda _: ws, start_worker=False, llm='unused')
        session.append(base64.b64encode(bytes(6402)).decode())
        session.close()
        session.run()
        start = json.loads(ws.sent[0])
        self.assertEqual((start['type'], start['api_key'], start['sample_rate']), ('start', 'test-key', 16000))
        self.assertEqual(ws.sent[1:], [bytes(6400), bytes(2), '{"type": "stop"}'])
        events = session.poll()['events']
        self.assertEqual([event['type'] for event in events],
                         ['ready', 'speakers', 'enrollment', 'plain_transcript_partial',
                          'transcript', 'plain_transcript', 'done'])
        self.assertTrue(events[1]['speakers'][0]['enrolled'])
        self.assertEqual(events[2]['audio'], 'clip')
        self.assertEqual((events[4]['speaker'], events[4]['segment']), ('a', 1))
        self.assertEqual(events[5]['text'], '')

    def test_stop_drains_audio_and_final_corrections(self):
        ws = Socket()
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False)
        session.append(base64.b64encode(b'\0\0' * 1600).decode())
        session.close()
        session.run()
        self.assertEqual(ws.sent, [b'\0\0' * 1600, '{"type": "stop"}'])
        result = session.poll()
        self.assertTrue(result['finished'])
        self.assertEqual([e['type'] for e in result['events']], ['ready','transcript','transcript_edit','done'])
        self.assertEqual(session.key, '')
    def test_relay_counts_registration_completion_and_preserves_unassigned_text(self):
        speaker_ids = [f'speaker-{i}' for i in range(1, 9)]
        completion_order = speaker_ids[1:] + speaker_ids[:1]
        roster = [
            {'id': speaker, 'enrolled': False, 'speaker_created_at_s': i}
            for i, speaker in enumerate(speaker_ids)
        ]
        turns = [{'speaker': speaker, 'start': i, 'end': i + 1, 'text': f'正文 {i}'}
                 for i, speaker in enumerate(speaker_ids)]
        for limit in (1, 4, 6, 8):
            with self.subTest(limit=limit):
                admitted = set(completion_order[:limit])
                ws = Socket()
                ws.events.extend([
                    {'type': 'speakers', 'speakers': roster[::-1]},
                    {'type': 'segment', 'segment': 1, 'turns': turns},
                    *[{'type': 'enrollment', 'speaker': speaker, 'audio': speaker}
                      for speaker in completion_order],
                    {'type': 'speakers', 'speakers': [{**row, 'enrolled': True} for row in roster]},
                    {'type': 'segment', 'segment': 2, 'turns': turns},
                    {'type': 'transcript', 'speaker': completion_order[0], 'text': '第二位先完成注册'},
                    {'type': 'transcript', 'speaker': completion_order[-1], 'text': '第一位最后完成注册'},
                    {'type': 'profiles', 'profiles': [{'speaker': speaker, 'audio': speaker} for speaker in speaker_ids]},
                    {'type': 'done'},
                ])
                session = speaker_stream.Session('secret', lambda _: ws, start_worker=False, speaker_limit=limit)
                session.output = queue.Queue()  # This fixture drains events after the synchronous run.
                session.run()
                events = session.poll()['events'] + session.poll()['events']
                rosters = [e['speakers'] for e in events if e['type'] == 'speakers']
                self.assertEqual([row['id'] for row in rosters[0]], speaker_ids)
                self.assertEqual([row['id'] for row in rosters[1]], [s for s in speaker_ids if s in admitted])
                early, late = [e['turns'] for e in events if e['type'] == 'segment']
                self.assertEqual([turn['speaker'] for turn in early], [None] * len(turns))
                self.assertEqual([turn['speaker_candidate'] for turn in early], speaker_ids)
                # 名额满了以后，没进名额的人的话不再转发（连无署名的形式都不给）。
                self.assertEqual([turn['speaker'] for turn in late], [s for s in speaker_ids if s in admitted])
                self.assertEqual([turn['text'] for turn in late], [t['text'] for t in turns if t['speaker'] in admitted])
                notices = [e for e in events if e['type'] == 'speaker_limit']
                self.assertEqual(len(notices), 1)
                self.assertEqual(set(notices[0]['admitted']), admitted)
                self.assertEqual([e['speaker'] for e in events if e['type'] == 'enrollment'], completion_order[:limit])
                self.assertEqual([e['speaker'] for e in events if e['type'] == 'transcript'],
                                 [s for s in (completion_order[0], completion_order[-1]) if s in admitted])
                self.assertEqual([e['speaker'] for e in events[-2]['profiles']], [s for s in speaker_ids if s in admitted])
                self.assertEqual(events[-1]['type'], 'done')

    def test_registration_slots_are_stable_until_an_explicit_merge_frees_one(self):
        admission = speaker_stream.SpeakerAdmission(2)

        def roster(*ids, enrolled=()):
            rows = admission.filter_event({'type': 'speakers', 'speakers': [
                {'id': speaker, 'enrolled': speaker in enrolled} for speaker in ids
            ]})
            return {row['id'] for row in rows['speakers']}

        self.assertEqual(roster('a', 'b', 'c'), {'a', 'b', 'c'})
        self.assertEqual(roster('a', 'b', 'c', enrolled=('b',)), {'a', 'b', 'c'})
        self.assertEqual(roster('c', 'b', 'a', 'd', enrolled=('a', 'b')), {'a', 'b'})
        self.assertIsNone(admission.filter_event({'type': 'enrollment', 'speaker': 'c'}))
        admission.filter_event({'type': 'speaker_merge', 'from_speaker': 'b', 'into_speaker': 'a'})
        self.assertEqual(roster('a', 'c', 'd', enrolled=('a', 'c')), {'a', 'c'})
        late = admission.filter_event({'type': 'transcript_edit', 'speaker': 'b', 'text': '合并后的修正'})
        self.assertEqual(late['speaker'], 'a')

    def test_credentials_only_in_header(self):
        with patch('websockets.sync.client.connect') as connect:
            speaker_stream.connect_service('secret')
            args, kwargs = connect.call_args
            self.assertNotIn('secret', args[0])
            self.assertEqual(kwargs['additional_headers'], {'Authorization':'Bearer secret'})
    def test_error_does_not_expose_credentials(self):
        def fail(key): raise ValueError(key)
        session = speaker_stream.Session('secret', fail, start_worker=False)
        session.run()
        self.assertNotIn('secret', json.dumps(session.poll()))
        self.assertTrue(session.finished.is_set())

class LosslessWireTest(unittest.TestCase):
    """省流量（speaker-enroll 的 audio_format=flac、echo_known=0、codec=flac）：服务端在 ready 里确认后，中转上行发 FLAC、
    已知的人的音频传 FLAC、收到的 FLAC 转回 WAV、已知的人的音频按服务端原来会发回的样子补回。页面拿到的音频和原来逐字节相同。"""
    def setUp(self):
        if not speaker_stream.LOSSLESS:
            self.skipTest('soundfile / libsndfile 不可用')
        import numpy, soundfile
        self.np, self.sf = numpy, soundfile
        rng = numpy.random.default_rng(1)
        self.voice = (rng.normal(0, 3000, 16000 * 12)).astype('<i2')  # 12 秒：服务端只发回前 10 秒
    def server_wav(self, samples):
        """服务端原来的 wav_b64：16 位样本转浮点，再由 libsndfile 写成 PCM16 WAV。"""
        out = io.BytesIO()
        self.sf.write(out, samples.astype('float32') / 32768, 16000, format='WAV', subtype='PCM_16')
        return base64.b64encode(out.getvalue()).decode()
    def flac(self, samples):
        out = io.BytesIO()
        self.sf.write(out, samples, 16000, format='FLAC', subtype='PCM_16')
        return base64.b64encode(out.getvalue()).decode()
    def decode(self, encoded):
        return self.sf.read(io.BytesIO(base64.b64decode(encoded) if isinstance(encoded, str) else encoded), dtype='int16')[0]
    def session(self, ready, events):
        page_wav = self.server_wav(self.voice)  # 页面存的就是这种 16 kHz 单声道 16 位 WAV
        known = speaker_stream.known_message([{'id': 'k-a', 'audio': page_wav}, {'id': 'k-bad', 'audio': 'UklGRg=='}])
        ws = Socket()
        ws.events = [ready, *events, {'type': 'done'}]
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False, known=known)
        pcm = (self.np.arange(1600) % 400 * 40 - 8000).astype('<i2').tobytes()
        session.append(base64.b64encode(pcm).decode())
        session.close()
        session.run()
        return ws.sent, session.poll()['events'], pcm
    def test_flac_both_ways_and_no_echo_give_the_page_the_same_audio(self):
        mine = self.voice[:16000 * 4]
        events = [
            {'type': 'enrollment', 'speaker': 's1', 'version': 'v1', 'audio': self.flac(mine)},
            {'type': 'enrollment', 'speaker': 's2', 'version': 'known-1a2b', 'known': 'k-a'},
            {'type': 'profiles', 'profiles': [{'speaker': 's1', 'known': None, 'audio': self.flac(mine)},
                                              {'speaker': 's2', 'known': {'id': 'k-a', 'match': 0.7}}]},
        ]
        sent, seen, pcm = self.session({'type': 'ready', 'audio_format': 'flac', 'echo_known': False, 'codec': 'flac'}, events)
        known = json.loads(sent[0])['speakers']
        self.assertTrue(base64.b64decode(known[0]['audio']).startswith(b'fLaC'))
        self.assertTrue(self.np.array_equal(self.decode(known[0]['audio']), self.voice))
        self.assertEqual(known[1]['audio'], 'UklGRg==')  # 读不出的原样交给服务端判断
        self.assertTrue(sent[1].startswith(b'fLaC'))
        self.assertEqual(self.decode(sent[1]).tobytes(), pcm)
        by_type = {}
        for e in seen:
            by_type.setdefault(e['type'], []).append(e)
        enrolled, echoed = by_type['enrollment']
        self.assertEqual(enrolled['audio'], self.server_wav(mine))  # 和服务端原来发的 WAV 逐字节相同
        self.assertEqual(echoed['audio'], self.server_wav(self.voice[:16000 * 10]))  # 服务端原来发回的就是前 10 秒
        own, theirs = by_type['profiles'][0]['profiles']
        self.assertEqual(own['audio'], self.server_wav(mine))
        self.assertEqual(theirs['audio'], self.server_wav(self.voice[:16000 * 10]))
    def test_an_older_service_keeps_the_original_wire(self):
        wav = self.server_wav(self.voice[:16000 * 4])
        sent, seen, pcm = self.session({'type': 'ready'}, [{'type': 'enrollment', 'speaker': 's1', 'version': 'v1', 'audio': wav}])
        self.assertEqual(json.loads(sent[0])['speakers'][0]['audio'], self.server_wav(self.voice))
        self.assertEqual(sent[1], pcm)
        self.assertEqual(next(e for e in seen if e['type'] == 'enrollment')['audio'], wav)
    def test_asks_the_service_only_when_flac_is_at_hand(self):
        with patch('websockets.sync.client.connect') as connect:
            speaker_stream.connect_service('secret')
            self.assertTrue(connect.call_args[0][0].endswith('&audio_format=flac&echo_known=0&codec=flac'))
        with patch('websockets.sync.client.connect') as connect, patch.object(speaker_stream, 'LOSSLESS', False):
            speaker_stream.connect_service('secret')
            self.assertEqual(connect.call_args[0][0], speaker_stream.ENDPOINT)

class KnownBatchesTest(unittest.TestCase):
    """服务端支持分批（ready.known_batches）时，已认识的人约 0.5 MB 一批，只在没有音频等着发时发出；页面只收到最后一次确认。"""
    def clip(self, seconds):
        out = io.BytesIO()
        with wave.open(out, 'wb') as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(b'\x01\x02' * int(16000 * seconds))
        return base64.b64encode(out.getvalue()).decode()
    def test_split_keeps_every_person_and_stays_under_the_size(self):
        known = speaker_stream.known_message([{'id': f'p{i}', 'audio': self.clip(6)} for i in range(5)])
        batches = speaker_stream.known_batches(known)
        self.assertEqual([p['id'] for b in batches for p in json.loads(b)['speakers']], [f'p{i}' for i in range(5)])
        self.assertTrue(all(len(b) <= speaker_stream.KNOWN_BATCH_BYTES for b in batches))
        self.assertGreater(len(batches), 1)
        big = speaker_stream.known_message([{'id': 'long', 'audio': self.clip(30)}])
        self.assertEqual(len(speaker_stream.known_batches(big)), 1)  # 一个人超过上限也照样单独发
    def test_batches_go_between_audio_and_the_page_hears_once(self):
        class Service(Socket):
            def __init__(self):
                super().__init__(); self.events = [{'type': 'ready', 'known_batches': True}]; self.accepted = []
            def send(self, data):
                self.sent.append(data)
                frame = json.loads(data) if isinstance(data, str) else {}
                if frame.get('type') == 'known_speakers':
                    self.accepted += [p['id'] for p in frame['speakers']]
                    self.events.append({'type': 'known_speakers', 'accepted': list(self.accepted), 'thresholds': frame['thresholds']})
                if frame.get('type') == 'stop':
                    self.events.append({'type': 'done'})
        ws = Service()
        known = speaker_stream.known_message([{'id': f'p{i}', 'audio': self.clip(6)} for i in range(5)])
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False, known=known)
        session.append(base64.b64encode(b'\0\0' * 1600).decode())
        session.close()
        session.run()
        self.assertEqual(ws.sent[0], b'\0\0' * 1600)  # 先到的音频先发
        frames = [json.loads(f) for f in ws.sent[1:] if isinstance(f, str)]
        batches = [f for f in frames if f['type'] == 'known_speakers']
        self.assertGreater(len(batches), 1)
        self.assertEqual(frames[-1]['type'], 'stop')
        answers = [e for e in session.poll()['events'] if e.get('type') == 'known_speakers']
        self.assertEqual([a['accepted'] for a in answers], [[f'p{i}' for i in range(5)]])

class KnownSpeakersTest(unittest.TestCase):
    def test_known_speakers_sent_before_audio(self):
        known = speaker_stream.known_message([{'id': 'u-1', 'name': '王凯', 'hotwords': ['蓉城'], 'audio': 'UklGRg=='}])
        ws = Socket()
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False, known=known)
        session.append(base64.b64encode(b'\0\0' * 1600).decode())
        session.close()
        session.run()
        first = json.loads(ws.sent[0])
        self.assertEqual(first['type'], 'known_speakers')
        self.assertEqual(first['speakers'][0]['id'], 'u-1')
        self.assertEqual(first['thresholds'], {'match': 0.5, 'suspect': 0.3})
        self.assertEqual(ws.sent[1], b'\0\0' * 1600)
    def test_llm_sent_first_before_known_and_audio(self):
        llm = speaker_stream.llm_message('https://llm.example.com/compatible-mode/v1/', 'example-model', 'sk-test')
        known = speaker_stream.known_message([{'id': 'u-1', 'name': '王凯', 'hotwords': [], 'audio': 'UklGRg=='}])
        ws = Socket()
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False, known=known, llm=llm)
        session.append(base64.b64encode(b'\0\0' * 1600).decode())
        session.close()
        session.run()
        self.assertEqual(json.loads(ws.sent[0]), {'type': 'llm', 'base_url': 'https://llm.example.com/compatible-mode/v1', 'model': 'example-model', 'api_key': 'sk-test'})
        self.assertEqual(json.loads(ws.sent[1])['type'], 'known_speakers')
        self.assertEqual(ws.sent[2], b'\0\0' * 1600)

    def test_llm_message_needs_public_https(self):
        self.assertIsNone(speaker_stream.llm_message('http://127.0.0.1:11434/v1', 'qwen', ''))
        self.assertIsNone(speaker_stream.llm_message('https://localhost/v1', 'qwen', ''))
        self.assertIsNone(speaker_stream.llm_message('https://api.example.com/v1', '', 'k'))
        self.assertNotIn('api_key', json.loads(speaker_stream.llm_message('https://api.example.com/v1', 'm', '')))

    def test_known_speakers_follow_session_threshold(self):
        # 页面按上次会议记下的注册门槛筛人；服务端这次的门槛更高时，中转按 ready 里的再筛一遍，免得一位不够长就整批被拒。
        def clip(seconds):
            out = io.BytesIO()
            with wave.open(out, 'wb') as w:
                w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(b'\0\0' * int(16000 * seconds))
            return base64.b64encode(out.getvalue()).decode()
        def sent(people, ready_seconds):
            ws = Socket()
            ws.events = [{'type': 'ready', 'reference_ready_seconds': ready_seconds}]
            known = speaker_stream.known_message([{'id': ident, 'audio': audio} for ident, audio in people])
            session = speaker_stream.Session('secret', lambda key: ws, start_worker=False, known=known)
            session.append(base64.b64encode(b'\0\0' * 1600).decode())
            session.close()
            session.run()
            return ws.sent
        people = [('four', clip(4)), ('two', clip(2)), ('odd', 'UklGRg==')]
        frames = sent(people, 3)
        # 读不出长度的音频留给服务端判断
        self.assertEqual([s['id'] for s in json.loads(frames[0])['speakers']], ['four', 'odd'])
        self.assertEqual(frames[1], b'\0\0' * 1600)
        # 旧版服务端不给门槛：原样发
        self.assertEqual(len(json.loads(sent(people, None)[0])['speakers']), 3)
        # 没人够长：不发已知的人，直接送音频
        self.assertEqual(sent([('four', clip(4))], 5)[0], b'\0\0' * 1600)
    def test_known_speakers_validation(self):
        self.assertIsNone(speaker_stream.known_message([]))
        for bad in ([{'id': 'a', 'audio': ''}], [{'id': 'a', 'audio': 'x'}, {'id': 'a', 'audio': 'x'}], [{'id': 'a', 'audio': 'x'}] * 21, 'x'):
            with self.assertRaises(ValueError):
                speaker_stream.known_message(bad)
    def test_hotwords_forwarded(self):
        session = speaker_stream.Session('secret', lambda key: None, start_worker=False)
        session.hotwords([' 古蜀文明 ', '成都平原'])
        self.assertEqual(json.loads(session.input.get_nowait()), {'type': 'hotwords', 'hotwords': ['古蜀文明', '成都平原']})
        for bad in ('古蜀文明', ['x'] * 31, [''], [1]):
            with self.assertRaises(ValueError):
                session.hotwords(bad)
    def test_realtime_hotwords_frame_only_when_service_says_so(self):
        session = speaker_stream.Session('secret', lambda key: None, start_worker=False)
        with patch.object(speaker_stream, "REALTIME", True):
            session.hotwords(['古蜀文明'])
            self.assertTrue(session.input.empty())
            session.hotword_frames = True
            session.hotwords(['古蜀文明'])
        self.assertEqual(json.loads(session.input.get_nowait())['hotwords'], ['古蜀文明'])
    def test_gateway_closed_keeps_results_and_drops_later_audio(self):
        class Closing(Socket):
            def send(self, data): self.sent.append(data)
            def recv(self, timeout):
                if self.events: return json.dumps(self.events.pop(0))
                raise ConnectionError('closed with 1011')
        ws = Closing()
        ws.events = [{'type': 'ready'}, {'type': 'error', 'code': 'gateway_closed', 'message': 'gateway'}, {'type': 'transcript', 'text': '你好'}]
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False)
        session.run()
        result = session.poll()
        self.assertEqual([e['type'] for e in result['events']], ['ready', 'error', 'transcript'])
        self.assertTrue(result['finished'])
        session.append(base64.b64encode(b'\0\0' * 1600).decode())

    def test_service_error_does_not_end_session(self):
        ws = Socket()
        ws.events = [{'type': 'ready'}, {'type': 'error', 'message': 'bad known_speakers'}]
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False)
        session.close()
        session.run()
        types = [e['type'] for e in session.poll()['events']]
        self.assertEqual(types, ['ready', 'error', 'transcript', 'transcript_edit', 'done'])


class SpeakerLimitTest(unittest.TestCase):
    def test_removed_speaker_frees_the_slot_and_restore_needs_a_free_one(self):
        admission = speaker_stream.SpeakerAdmission(1)
        admission.filter_event({'type': 'speakers', 'speakers': [{'id': 'a', 'enrolled': True}]})
        self.assertTrue(admission.full)
        # 页面移除 a：名额让出，a 之后的话不再转给页面，b 可以注册进来。
        admission.release('a')
        self.assertFalse(admission.full)
        self.assertIsNone(admission.filter_event({'type': 'transcript', 'speaker': 'a', 'text': '移除后的话'}))
        listed = admission.filter_event({'type': 'speakers', 'speakers': [{'id': 'a', 'enrolled': True}, {'id': 'b', 'enrolled': True}]})
        self.assertEqual([s['id'] for s in listed['speakers']], ['b'])
        self.assertEqual(admission.notice(), {'type': 'speaker_limit', 'limit': 1, 'admitted': ['b']})
        # 满了加不回；b 也移除后 a 能加回，又能收到他的话。
        self.assertFalse(admission.restore('a'))
        admission.release('b')
        self.assertTrue(admission.restore('a'))
        self.assertIsNotNone(admission.filter_event({'type': 'transcript', 'speaker': 'a', 'text': '加回后的话'}))
        self.assertIsNone(admission.filter_event({'type': 'transcript', 'speaker': 'b', 'text': '已移除'}))

    def test_page_merge_is_forwarded_to_the_service(self):
        session = speaker_stream.Session('secret', lambda _: None, start_worker=False)
        session.merge('spk_b', 'spk_a')
        self.assertEqual(json.loads(session.input.get_nowait()), {'type': 'merge_speakers', 'from_speaker': 'spk_b', 'into_speaker': 'spk_a'})
        for bad in (('spk_a', 'spk_a'), ('', 'spk_a'), (None, 'spk_a')):
            with self.assertRaises(ValueError):
                session.merge(*bad)

    def test_page_removal_without_a_limit_is_a_no_op(self):
        session = speaker_stream.Session('secret', lambda _: None, start_worker=False)
        self.assertTrue(session.speaker_visibility('a', True))
        self.assertTrue(session.speaker_visibility('a', False))
        with self.assertRaises(ValueError):
            session.speaker_visibility('', True)

    def test_after_slots_fill_live_text_and_other_speakers_are_dropped(self):
        admission = speaker_stream.SpeakerAdmission(1)
        self.assertIsNotNone(admission.filter_event({'type': 'partial', 'segment': 1, 'text': '谁说的都有可能'}))
        self.assertIsNotNone(admission.filter_event({'type': 'plain_transcript', 'segment': 1, 'text': '谁说的都有可能'}))
        self.assertIsNone(admission.notice())
        admission.filter_event({'type': 'enrollment', 'speaker': 'a'})
        self.assertEqual(admission.notice(), {'type': 'speaker_limit', 'limit': 1, 'admitted': ['a']})
        self.assertIsNone(admission.notice())  # 只发一次
        self.assertIsNone(admission.filter_event({'type': 'partial', 'segment': 2, 'text': '第五个人的话'}))
        # 不分人的普通识别原文同样可能是名额外的人说的。
        for kind in ('plain_transcript', 'plain_transcript_partial', 'plain_transcript_failure'):
            self.assertIsNone(admission.filter_event({'type': kind, 'segment': 2, 'text': '第五个人的话'}))
        self.assertIsNone(admission.filter_event({'type': 'transcript', 'speaker': 'b', 'text': '没进名额'}))
        self.assertIsNone(admission.filter_event({'type': 'transcript_partial', 'speaker': 'b', 'text': '没进名额'}))
        segment = admission.filter_event({'type': 'segment', 'segment': 2, 'turns': [
            {'speaker': 'a', 'text': '留下'}, {'speaker': 'b', 'text': '去掉'}, {'speaker': None, 'text': '无署名去掉'}]})
        self.assertEqual(segment['turns'], [{'speaker': 'a', 'text': '留下'}])


class RelayRobustnessTest(unittest.TestCase):
    def test_slow_page_loses_only_replaceable_events(self):
        session = speaker_stream.Session('secret', lambda key: None, start_worker=False)
        session.emit({'type': 'transcript', 'speaker': 'a', 'text': '定稿'})
        for i in range(speaker_stream.EVENT_LIMIT):
            session.emit({'type': 'transcript_partial', 'speaker': 'a', 'text': str(i)})
        self.assertFalse(session.stopping.is_set())
        events = []
        while True:
            rows = session.poll()['events']
            if not rows:
                break
            events += rows
        self.assertEqual(events[0], {'type': 'transcript', 'speaker': 'a', 'text': '定稿'})
        self.assertLessEqual(len(events), speaker_stream.EVENT_LIMIT // 2 + 1)
        self.assertEqual(events[-1]['text'], str(speaker_stream.EVENT_LIMIT - 1))  # 最新的中间结果还在

    def test_page_that_stops_reading_ends_the_session(self):
        session = speaker_stream.Session('secret', lambda key: None, start_worker=False)
        with self.assertRaises(ValueError):
            for _ in range(speaker_stream.EVENT_LIMIT + 2):
                session.emit({'type': 'transcript', 'speaker': 'a', 'text': '定稿不能丢'})
        self.assertTrue(session.stopping.is_set())

    def test_abort_frees_the_slot_at_once(self):
        sessions = speaker_stream.StreamSessions()
        real = speaker_stream.Session
        with patch.object(speaker_stream, 'Session', lambda *a, **k: real('k', lambda key: None, start_worker=False)):
            idents = [sessions.start('k') for _ in range(4)]
            with self.assertRaises(ValueError):
                sessions.start('k')
            sessions.abort(idents[0])
            sessions.start('k')  # 不用等旧会话收尾
            sessions.get(idents[1]).finished.set()
            sessions.start('k')  # 已结束的会话不占名额

    def test_aborted_session_closes_without_stop_or_error(self):
        ws = Socket()
        session = speaker_stream.Session('secret', lambda key: ws, start_worker=False)
        session.abort()
        session.run()
        self.assertNotIn('{"type": "stop"}', ws.sent)
        self.assertFalse(any(e['type'] == 'error' for e in session.poll()['events']))

    def test_errors_name_the_real_cause(self):
        class Rejected(Exception):
            response = type('R', (), {'status_code': 401})()
        def reject(key): raise Rejected()
        session = speaker_stream.Session('secret', reject, start_worker=False)
        session.run()
        error = [e for e in session.poll()['events'] if e['type'] == 'error'][0]
        self.assertEqual(error['code'], 'relay_auth')
        def drop(key): raise OSError('network is unreachable')
        session = speaker_stream.Session('secret', drop, start_worker=False)
        session.run()
        error = [e for e in session.poll()['events'] if e['type'] == 'error'][0]
        self.assertEqual(error['code'], 'relay_network')
        self.assertNotIn('API key', error['message'])


class RegionTest(unittest.TestCase):
    def tearDown(self):
        speaker_stream.use(LEGACY)

    def test_regions_are_realtime_and_custom_urls_are_checked(self):
        for url in speaker_stream.REGIONS.values():
            self.assertTrue(speaker_stream.is_realtime(url))
        self.assertTrue(speaker_stream.allowed_url('wss://asr.example.com/v1/multi-speaker-separation/realtime'))
        for bad in ('ws://asr.example.com/x', 'https://asr.example.com/x', 'wss://user:pw@asr.example.com/x', 'wss:///x', 'wss://a.example/x#f', None):
            self.assertFalse(speaker_stream.allowed_url(bad), bad)

    def test_use_switches_endpoint_and_protocol(self):
        speaker_stream.use(speaker_stream.REGIONS['global'])
        self.assertTrue(speaker_stream.REALTIME)
        self.assertEqual(speaker_stream.ENDPOINT, speaker_stream.REGIONS['global'])
        speaker_stream.use(LEGACY)
        self.assertFalse(speaker_stream.REALTIME)
