"""Authenticated speaker-enroll streaming relay; credentials stay on this device."""
import base64
import collections
import io
import json
import queue
import threading
import time
import os
import wave
from urllib.parse import urlsplit
from session_base import Session as BaseSession, Sessions

# 多人会议转写服务：按地区选正式服务（中国大陆 / 海外），或自建服务的地址。两个地区的 Key 分开保存。
REALTIME_PATH = '/v1/multi-speaker-separation/realtime'
REGIONS = {'cn': 'wss://solution.fourhz.cn' + REALTIME_PATH, 'global': 'wss://solution.fourhz.ai' + REALTIME_PATH}
# 启动时用 FOURHZ_STREAM_URL 指定的地址视为自建服务，优先于保存的地区。
ENV_URL = os.environ.get('FOURHZ_STREAM_URL', '').strip()
ENDPOINT = REGIONS['cn']
REALTIME = True


def is_realtime(endpoint):
    return urlsplit(endpoint).path.rstrip('/').endswith(REALTIME_PATH)


def use(endpoint):
    """切换当前使用的服务地址（只在没有进行中的会话时调用）。"""
    global ENDPOINT, REALTIME
    ENDPOINT, REALTIME = endpoint, is_realtime(endpoint)


def allowed_url(url):
    """自建服务地址：wss、有主机名、不带账号和片段。"""
    if not isinstance(url, str) or len(url) > 500:
        return False
    parts = urlsplit(url.strip())
    return parts.scheme == 'wss' and bool(parts.hostname) and not parts.username and not parts.password and not parts.fragment

# Bandwidth without changing a sample (speaker-enroll docs/API.md 连接): audio frames up as FLAC (about half the bytes),
# enrollment audio down as FLAC, and a recognized known person's own audio not sent back. The page sees what it always
# did: FLAC is turned back into the same WAV here, and the known person's audio is put back from what this relay sent.
# Only with a service that confirms the three in `ready`; without libsndfile the relay keeps the original wire.
try:
    import numpy
    import soundfile
    LOSSLESS = 'FLAC' in soundfile.available_formats()
except Exception:  # an install without soundfile/libsndfile
    numpy = soundfile = None
    LOSSLESS = False
LOSSLESS_QUERY = '&audio_format=flac&echo_known=0&codec=flac'
KNOWN_ECHO_SECONDS = 10  # the service's copy back of a known person's audio is its first 10 s (16 kHz mono)
# Known people in messages of about this size, each sent only while no audio is waiting: one message of up to 20 people
# x 30 s is up to 26 MB as WAV (over the service's 16 MiB limit), and would hold the audio behind it for seconds.
KNOWN_BATCH_BYTES = 512 * 1024

def known_batches(message, limit=KNOWN_BATCH_BYTES):
    """The `known_speakers` frame split into frames of about `limit` bytes (one person alone when larger)."""
    frame = json.loads(message)
    batches, current = [], []
    for person in frame['speakers']:
        if current and len(json.dumps({**frame, 'speakers': current + [person]})) > limit:
            batches.append(current)
            current = []
        current.append(person)
    if current:
        batches.append(current)
    return [json.dumps({**frame, 'speakers': batch}) for batch in batches]

def connect_service(key):
    from websockets.sync.client import connect
    if REALTIME:
        return connect(ENDPOINT, open_timeout=10, close_timeout=2, max_size=None)
    return connect(ENDPOINT + (LOSSLESS_QUERY if LOSSLESS else ''), additional_headers={'Authorization': 'Bearer ' + key},
                   open_timeout=10, close_timeout=2, max_size=None)

def solution_events(event):
    """把 Solution 增量事件转换为网页使用的逐人结果和剩余原文。"""
    kind = event['type']
    if kind == 'merge':
        removed = event['gone']
        for speaker in removed if isinstance(removed, list) else [removed]:
            yield {'type': 'speaker_merge', 'from_speaker': speaker, 'into_speaker': event['keep']}
        return
    if 'speaker_id' in event:
        event['speaker'] = event.pop('speaker_id')
    if 'segment_id' in event:
        event['segment'] = event.pop('segment_id')
    if kind == 'speakers':
        for person in event['speakers']:
            person['enrolled'] = isinstance(person.get('enroll'), dict)
            person['progress'] = person.get('speech', 0)
    elif kind == 'segment':
        for turn in event.get('turns', []):
            turn['speaker'] = turn.pop('speaker_id', None)
    elif kind == 'enrollment':
        event['audio'] = event.pop('wav_b64', '')
    elif kind == 'transcript':
        assigned = event.get('speaker') and event.get('enrollment_used')
        if not assigned:
            event['speaker'] = None
        event['type'] = 'transcript' if assigned else 'plain_transcript'
        if not event.get('final'):
            event['type'] += '_partial'
    elif kind == 'transcript_failure':
        event['type'] = 'target_failure'
    yield event


def flac_frame(pcm):
    """100 ms of the page's s16le 16 kHz mono audio as one FLAC file (codec=flac)."""
    buf = io.BytesIO()
    soundfile.write(buf, numpy.frombuffer(pcm, '<i2'), 16000, format='FLAC', subtype='PCM_16')
    return buf.getvalue()

def recode(encoded, fmt):
    """Base64 audio (WAV or FLAC) -> base64 `fmt` ('WAV' or 'FLAC') holding the same 16-bit samples; audio that
    cannot be read goes on unchanged, for the service or the page to judge."""
    try:
        samples, rate = soundfile.read(io.BytesIO(base64.b64decode(encoded)), dtype='int16')
    except Exception:
        return encoded
    buf = io.BytesIO()
    soundfile.write(buf, samples, rate, format=fmt, subtype='PCM_16')
    return base64.b64encode(buf.getvalue()).decode()

def known_echo(encoded):
    """What the service would have sent back for a known person: the first 10 s of the page's 16 kHz mono WAV, as WAV.
    The page only sends such WAVs; anything else goes back unchanged."""
    try:
        samples, rate = soundfile.read(io.BytesIO(base64.b64decode(encoded)), dtype='int16')
    except Exception:
        return encoded
    if rate != 16000 or samples.ndim != 1:
        return encoded
    buf = io.BytesIO()
    soundfile.write(buf, samples[:KNOWN_ECHO_SECONDS * rate], rate, format='WAV', subtype='PCM_16')
    return base64.b64encode(buf.getvalue()).decode()

# Voiceprint similarity to a known person: from 0.5 it is used without asking (service defaults are 0.6 / 0.45). The
# page only sends this meeting's earlier speakers when it reconnects and no longer asks about suspects (0.3–0.5).
# The service's AliMeeting simulation (2026-11-17, 20 known people sent): someone absent was auto-matched to another
# known person 8.5% of the time at 0.45 and 1.6% at 0.5, while the person present was still auto-matched 98.3% of
# the time.
KNOWN_THRESHOLDS = {'match': 0.5, 'suspect': 0.3}

def known_message(speakers):
    """Validate this meeting's earlier speakers (re-sent on reconnect); build the `known_speakers` frame (before audio)."""
    if not isinstance(speakers, list) or len(speakers) > 20:
        raise ValueError('invalid known speakers')
    rows, seen = [], set()
    for item in speakers:
        if not isinstance(item, dict):
            raise ValueError('invalid known speaker')
        ident, name, hotwords, audio = item.get('id'), item.get('name'), item.get('hotwords', []), item.get('audio')
        if not isinstance(ident, str) or not ident or len(ident) > 64 or ident in seen:
            raise ValueError('invalid known speaker id')
        if name is not None and not isinstance(name, str):
            raise ValueError('invalid known speaker name')
        if not isinstance(hotwords, list) or not all(isinstance(w, str) for w in hotwords):
            raise ValueError('invalid known speaker hotwords')
        if not isinstance(audio, str) or not audio:
            raise ValueError('invalid known speaker audio')
        seen.add(ident)
        rows.append({'id': ident, 'name': name or None, 'hotwords': hotwords[:20], 'audio': audio})
    return json.dumps({'type': 'known_speakers', 'speakers': rows, 'thresholds': KNOWN_THRESHOLDS}) if rows else None

def wav_seconds(encoded):
    """Length of a base64 wav in seconds; None when it cannot be read as a wav."""
    try:
        with wave.open(io.BytesIO(base64.b64decode(encoded))) as clip:
            return clip.getnframes() / clip.getframerate()
    except Exception:  # anything unreadable is left for the service to judge
        return None

def fit_known(message, ready_seconds):
    """Drop known people whose audio is shorter than this session's `ready.reference_ready_seconds`.
    The page filters with the threshold it saw in its last meeting; if the service has raised it since, one short
    clip would make the service reject the whole list. The service accepts its own enrollment audio for a known
    person, so its minimum for known people is never above this threshold. None when nobody is left."""
    try:
        minimum = float(ready_seconds)
    except (TypeError, ValueError):
        return message
    if not message or not minimum > 0:
        return message
    frame = json.loads(message)
    lengths = [wav_seconds(s['audio']) for s in frame['speakers']]
    frame['speakers'] = [s for s, seconds in zip(frame['speakers'], lengths) if seconds is None or seconds >= minimum]
    return json.dumps(frame) if frame['speakers'] else None

def llm_message(endpoint, model, key):
    """The `llm` frame from the assistant's model settings: the online service keeps no LLM of its own, so without it
    names and hotwords are not found. None when the service could not reach the address (not https, or this machine)."""
    parts = urlsplit(endpoint) if isinstance(endpoint, str) else None
    host = (parts.hostname or '') if parts else ''
    if not parts or parts.scheme != 'https' or host == 'localhost' or host.startswith('127.') or host == '::1':
        return None
    if not isinstance(model, str) or not model.strip() or len(model) > 120:
        return None
    frame = {'type': 'llm', 'base_url': endpoint.rstrip('/'), 'model': model.strip()}
    if key:
        frame['api_key'] = key
    return json.dumps(frame, ensure_ascii=False)


class SpeakerAdmission:
    """Admit speakers when the service confirms registration, up to `limit` people.

    Once the slots are full, nothing from anyone else reaches the page: their transcripts, the unattributed MOSS live
    text and plain ASR text (it could be anyone) and segment turns that belong to no admitted speaker are dropped. A
    one-time `speaker_limit` event tells the page which speakers are kept so it can clear earlier text from the others.
    """

    def __init__(self, limit):
        self.limit = limit
        self.admitted = set()
        self.aliases = {}
        self.announced = False
        # Speakers the user removed on the page: they give their slot back and do not take one again until restored.
        self.released = set()

    @property
    def full(self):
        return len(self.admitted) >= self.limit

    def notice(self):
        """The `speaker_limit` event, once, right after the last slot fills."""
        if not self.full or self.announced:
            return None
        self.announced = True
        return {'type': 'speaker_limit', 'limit': self.limit, 'admitted': sorted(self.admitted)}

    def canonical(self, speaker):
        if not isinstance(speaker, str) or not speaker:
            return None
        while speaker in self.aliases:
            speaker = self.aliases[speaker]
        return speaker

    def admit(self, speaker):
        speaker = self.canonical(speaker)
        if speaker is None or speaker in self.released:
            return None
        if len(self.admitted) < self.limit:
            self.admitted.add(speaker)
        return speaker if speaker in self.admitted else None

    def release(self, speaker):
        """The page removed this speaker: free the slot so someone else can register in it."""
        speaker = self.canonical(speaker)
        if speaker is None:
            return
        self.released.add(speaker)
        if speaker in self.admitted:
            self.admitted.remove(speaker)
            self.announced = False  # when the slots fill again the page hears which speakers are kept

    def restore(self, speaker):
        """The page brought a removed speaker back: they take a slot again, unless all are taken (False)."""
        speaker = self.canonical(speaker)
        if speaker is None:
            return False
        if speaker not in self.admitted and len(self.admitted) >= self.limit:
            return False
        self.released.discard(speaker)
        self.admitted.add(speaker)
        return True

    def filter_event(self, event):
        kind = event.get('type')
        if kind == 'speakers':
            roster = event.get('speakers') or []
            for entry in roster:
                if entry.get('enrolled') is True:
                    self.admit(entry.get('id'))
            # Keep collecting voices visible until all registration slots fill.
            if all(type(entry.get('speaker_created_at_s')) in (int, float) for entry in roster):
                roster = sorted(roster, key=lambda entry: entry['speaker_created_at_s'])
            full = len(self.admitted) >= self.limit
            return {**event, 'speakers': [
                entry for entry in roster if entry.get('id') in self.admitted
                or (not full and entry.get('enrolled') is not True)
            ]}
        if kind == 'speaker_merge':
            source = self.canonical(event.get('from_speaker'))
            target = self.canonical(event.get('into_speaker'))
            if not source or not target or source == target:
                return None
            self.aliases[source] = target
            if source in self.admitted:
                self.admitted.remove(source)
                self.admitted.add(target)
            return {**event, 'from_speaker': source, 'into_speaker': target}
        if kind in ('partial', 'plain_transcript', 'plain_transcript_partial', 'plain_transcript_failure'):
            # MOSS live text and plain ASR text name nobody; once the slots are full it may well be someone not kept.
            return None if self.full else event
        if kind == 'segment':
            # Before the slots fill, carry the provisional role so earlier text can be attributed after registration.
            # After they fill, keep only the admitted speakers' turns.
            filtered = []
            for turn in event.get('turns') or []:
                speaker = self.canonical(turn.get('speaker'))
                if speaker in self.admitted:
                    filtered.append({**turn, 'speaker': speaker})
                elif self.full:
                    continue
                elif speaker:
                    filtered.append({**turn, 'speaker': None, 'speaker_candidate': speaker})
                else:
                    filtered.append({**turn, 'speaker': speaker})
            return {**event, 'turns': filtered}
        if kind == 'profiles':
            return {**event, 'profiles': [entry for entry in (event.get('profiles') or []) if entry.get('speaker') in self.admitted]}
        if kind == 'memory_snapshot':
            return {**event, 'users': {
                speaker: memory for speaker, memory in (event.get('users') or {}).items() if speaker in self.admitted
            }}
        speaker = event.get('speaker')
        if isinstance(speaker, str) and speaker:
            speaker = self.admit(speaker) if kind == 'enrollment' else self.canonical(speaker)
            return {**event, 'speaker': speaker} if speaker in self.admitted else None
        return event


# Events the page can lose without losing content: a later one of the same kind replaces them.
REPLACEABLE = ('partial', 'transcript_partial', 'plain_transcript_partial', 'target_progress')
EVENT_LIMIT = 2048  # about several minutes of events; beyond this the page has really stopped reading


class Session(BaseSession):
    def __init__(self, key, connector=connect_service, start_worker=True, known=None, llm=None, speaker_limit=None):
        super().__init__(key, connector, False)
        # The page polls every ~0.2 s, but a busy or backgrounded page can stall for a while. Keep events in a large
        # buffer and, when it fills, drop the oldest replaceable ones; only a page that has stopped reading ends it.
        self.events = collections.deque()
        self.events_lock = threading.Lock()
        self.aborted = threading.Event()
        self.failure = None  # why the relay ended on its own: 'auth', 'idle', 'network', 'slow'
        self.speaker_admission = SpeakerAdmission(speaker_limit) if speaker_limit is not None else None
        self.admission_lock = threading.Lock()  # the relay thread filters events while a page request removes a speaker
        # Set when the service reports `gateway_closed`: it sends what it has, then closes (1011) and ignores later audio.
        self.gateway_closed = False
        self.hotword_frames = False  # realtime: whether `ready.options.hotwords` allows a mid-session hotwords frame
        # Sent right after `ready`, before any queued audio (see run).
        self.llm, self.known = llm, known
        # How audio travels with this service, from `ready` (see LOSSLESS_QUERY); the original wire until then.
        self.flac_up = self.flac_down = self.no_echo = False
        # Known people still to send in batches (a service with ready.known_batches), and how many sent wait an answer.
        self.known_queue, self.known_waiting = collections.deque(), 0
        self.known_audio = {s['id']: s['audio'] for s in json.loads(known)['speakers']} if known else {}
        if start_worker:
            self.thread = threading.Thread(target=self.run, daemon=True)
            self.thread.start()

    def emit(self, data):
        with self.events_lock:
            self.events.append(data)
            if len(self.events) > EVENT_LIMIT // 2:
                for index, event in enumerate(self.events):
                    if isinstance(event, dict) and event.get('type') in REPLACEABLE:
                        del self.events[index]
                        break
            if len(self.events) > EVENT_LIMIT:
                self.stopping.set()
                raise ValueError('preview consumer is too slow')

    def poll(self):
        self.last_use = time.monotonic()
        with self.events_lock:
            rows = [self.events.popleft() for _ in range(min(64, len(self.events)))]
        return {'events': rows, 'finished': self.finished.is_set() and not self.events}

    def abort(self):
        """The page gave up on this session (it reconnects with a new one): close at once and free the slot."""
        self.aborted.set()
        self.stopping.set()

    def merge(self, source, target):
        """The user says two listed speakers are one person: forward the service's merge_speakers (source goes into target)."""
        if not all(isinstance(v, str) and 0 < len(v) <= 128 for v in (source, target)) or source == target:
            raise ValueError('invalid merge')
        if self.stopping.is_set() or self.finished.is_set():
            raise ValueError('session ended')
        try:
            self.input.put_nowait(json.dumps({'type': 'merge_speakers', 'from_speaker': source, 'into_speaker': target}))
        except queue.Full:
            raise ValueError('connection is too slow')
        self.last_use = time.monotonic()

    def speaker_visibility(self, speaker, removed):
        """The page removed (or restored) a speaker. With a speaker limit, removal frees the slot; a restore fails when
        all slots are taken. Returns whether the change applies."""
        if not isinstance(speaker, str) or not 0 < len(speaker) <= 128 or not isinstance(removed, bool):
            raise ValueError('invalid speaker')
        self.last_use = time.monotonic()
        if self.speaker_admission is None:
            return True
        with self.admission_lock:
            if removed:
                self.speaker_admission.release(speaker)
                return True
            return self.speaker_admission.restore(speaker)

    def append(self, encoded):
        # Audio after `gateway_closed` is not processed; drop it so the page shows the service's error, not a failed request.
        if self.gateway_closed:
            self.last_use = time.monotonic()
            return
        super().append(encoded)

    def enqueue_audio(self, raw):
        # Backpressure this HTTP sender while the WebSocket drains. queue.Full
        # tells the caller exactly which chunk still needs to be sent.
        self.input.put(raw, timeout=.25)

    def hotwords(self, words):
        """Forward meeting-wide hotwords; the service replaces any earlier list."""
        if not isinstance(words, list) or len(words) > 30 or not all(isinstance(w, str) and 0 < len(w.strip()) <= 64 for w in words):
            raise ValueError('invalid hotwords')
        if self.stopping.is_set() or self.finished.is_set():
            raise ValueError('session ended')
        if REALTIME and not self.hotword_frames:
            # The realtime service takes a hotwords frame only when `ready.options.hotwords` is true; an older one
            # treats it as an invalid control frame and ends the session.
            return
        try:
            self.input.put_nowait(json.dumps({'type': 'hotwords', 'hotwords': [w.strip() for w in words]}, ensure_ascii=False))
        except queue.Full:
            raise ValueError('connection is too slow')
        self.last_use = time.monotonic()

    def known_answered(self, event):
        """Whether the page should see this event: of the service's answers to the known batches, only the last (with
        all the ids accepted), so the page hears once that its known people are in."""
        if self.known_waiting and (event.get('type') == 'known_speakers' or event.get('type') == 'error'
                                   and str(event.get('message', '')).startswith('known_speakers')):
            self.known_waiting -= 1
            return event.get('type') == 'error' or not (self.known_waiting or self.known_queue)
        return True

    def restore_audio(self, event):
        """Enrollment and profile audio as the page always had it: WAV, and a known person's own audio included."""
        kind = event.get('type')
        items = [event] if kind == 'enrollment' else event.get('profiles') or [] if kind == 'profiles' else []
        for item in items:
            if not isinstance(item, dict):
                continue
            if isinstance(item.get('audio'), str) and self.flac_down:
                item['audio'] = recode(item['audio'], 'WAV')
            elif 'audio' not in item and self.no_echo:
                known = item.get('known')
                known = known.get('id') if isinstance(known, dict) else known
                if known in self.known_audio:
                    item['audio'] = known_echo(self.known_audio[known])

    def run(self):
        try:
            with self.connector(self.key) as ws:
                if REALTIME:
                    ws.send(json.dumps({'type': 'start', 'api_key': self.key, 'sample_rate': 16000,
                                        'known_speakers': True, 'latency': 'low', 'long_session': True,
                                        'continue_on_target_error': True}))
                ready = json.loads(ws.recv(timeout=30))
                if ready.get('type') != 'ready':
                    raise ValueError('invalid handshake')
                commands = not REALTIME or ready.get('options', {}).get('known_speakers') is True
                self.hotword_frames = ready.get('options', {}).get('hotwords') is True
                if REALTIME:
                    ready.update(plain_transcript=True, solution=True)
                self.emit(ready)
                lossless = not REALTIME and LOSSLESS and ready.get('codec') in ('pcm', 'flac')  # a service that knows the options
                self.flac_up = lossless and ready.get('codec') == 'flac'
                self.flac_down = lossless and ready.get('audio_format') == 'flac'
                self.no_echo = lossless and ready.get('echo_known') is False
                known = fit_known(self.known, ready.get('reference_ready_seconds')) if commands else None
                if known and lossless:  # the service reads known people's audio by its content: FLAC, same samples
                    frame = json.loads(known)
                    for person in frame['speakers']:
                        person['audio'] = recode(person['audio'], 'FLAC')
                    known = json.dumps(frame)
                if known and ready.get('known_batches') is True:  # sent between audio frames, see the loop below
                    self.known_queue.extend(known_batches(known))
                    known = None
                # Both frames must precede the first audio frame; known people need this session's threshold first.
                for frame in (None if REALTIME else self.llm, known):
                    if frame:
                        ws.send(frame)
                deadline = None
                while True:
                    if self.aborted.is_set():
                        break
                    if time.monotonic() - self.last_use > 30:
                        self.failure = 'idle'
                        raise TimeoutError('client disconnected')
                    try:
                        item = self.input.get_nowait()
                        if REALTIME and isinstance(item, bytes):
                            for start in range(0, len(item), 6400):
                                ws.send(item[start:start + 6400])
                        elif commands:
                            ws.send(flac_frame(item) if self.flac_up and isinstance(item, bytes) else item)
                    except queue.Empty:
                        if self.known_queue and deadline is None:  # no audio waiting: the next known batch
                            ws.send(self.known_queue.popleft())
                            self.known_waiting += 1
                            continue
                        if self.stopping.is_set() and deadline is None:
                            ws.send(json.dumps({'type': 'stop'}))
                            deadline = time.monotonic() + 180
                    if deadline and time.monotonic() > deadline:
                        raise TimeoutError('completion timed out')
                    try:
                        event = json.loads(ws.recv(timeout=.01))
                    except TimeoutError:
                        continue
                    if not isinstance(event, dict):
                        raise ValueError('invalid event')
                    self.restore_audio(event)
                    if not self.known_answered(event):
                        continue
                    for message in solution_events(event) if REALTIME else [event]:
                        with self.admission_lock:
                            visible = self.speaker_admission.filter_event(message) if self.speaker_admission else message
                            notice = self.speaker_admission.notice() if self.speaker_admission else None
                        if visible is not None:
                            self.emit(visible)
                        if notice:
                            self.emit(notice)
                    if event.get('type') == 'error' and event.get('code') == 'gateway_closed':
                        self.gateway_closed = True
                    if event.get('type') == 'done':
                        break
        except Exception as error:
            # After `gateway_closed` the close is expected and the page already has the reason.
            if not self.gateway_closed and not self.aborted.is_set():
                status = getattr(getattr(error, 'response', None), 'status_code', None)
                if status in (401, 403):
                    self.failure = 'auth'
                elif isinstance(error, ValueError) and 'too slow' in str(error):
                    self.failure = 'slow'
                elif self.failure is None:
                    self.failure = 'network'
                message = {
                    'auth': '多人会议服务鉴权失败，请检查「服务与密钥」里的多人会议专用 API key。',
                    'idle': '页面长时间没有响应，转写已暂停；回到页面后会自动重新连接。',
                    'slow': '页面处理不过来，转写已暂停；会自动重新连接。',
                    'network': '与多人会议服务的连接中断；会自动重新连接，录音不受影响。',
                }[self.failure]
                with self.events_lock:  # bypass the size check: the reason must reach the page
                    self.events.append({'type': 'error', 'fatal': True, 'code': f'relay_{self.failure}', 'message': message})
        finally:
            self.key = ''
            self.finished.set()

class StreamSessions(Sessions):
    def abort(self, ident):
        session = self.get(ident)
        session.abort()
        with self.lock:
            self.items.pop(ident, None)

    def busy(self):
        """还有会话在和转写服务通信（这时不能切换服务地区）。"""
        with self.lock:
            return any(not s.finished.is_set() and not s.aborted.is_set() for s in self.items.values())

    def start(self, key, known=None, llm=None, speaker_limit=None):
        import secrets
        if speaker_limit is not None and (type(speaker_limit) is not int or not 1 <= speaker_limit <= 8):
            raise ValueError('invalid speaker limit')
        with self.lock:
            for ident, session in list(self.items.items()):
                if session.finished.is_set() and time.monotonic() - session.last_use > 30:
                    del self.items[ident]
            # Only sessions still talking to the service count: a finished or aborted one no longer holds a slot.
            if sum(not s.finished.is_set() and not s.aborted.is_set() for s in self.items.values()) >= 4 or len(self.items) >= 32:
                raise ValueError('too many sessions')
            ident = secrets.token_urlsafe(24)
            self.items[ident] = Session(key, known=known, llm=llm, speaker_limit=speaker_limit)
            return ident

sessions = StreamSessions()
