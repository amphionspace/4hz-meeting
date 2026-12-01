"""Bounded, opt-in connection for processed speaker previews."""
import base64
import hashlib
import io
import json
import math
import queue
import re
import secrets
import threading
import time
import wave

class Session:
    def __init__(self, key, connector, start_worker=True):
        self.key = key
        self.connector = connector
        self.input = queue.Queue(maxsize=12)
        self.output = queue.Queue(maxsize=16)
        self.stopping = threading.Event()
        self.finished = threading.Event()
        self.sent = 0
        self.roster = set()
        self.waiting = {}
        self.seen = set()
        self.claimed = set()
        self.claim_lock = threading.Lock()
        self.auto_lock = threading.Lock()
        self.auto_ids = set()
        self.auto_refs = {}
        self.auto_limit = None
        self.last_use = time.monotonic()
        self.thread = threading.Thread(target=self.run, daemon=True) if start_worker else None
        if self.thread:
            self.thread.start()

    def emit(self, data):
        try:
            self.output.put_nowait(data)
        except queue.Full:
            self.stopping.set()
            raise ValueError('preview consumer is too slow')

    def append(self, encoded):
        if self.stopping.is_set() or self.finished.is_set():
            raise ValueError('session ended')
        if not isinstance(encoded, str) or len(encoded) > 44000:
            raise ValueError('invalid audio')
        raw = base64.b64decode(encoded, validate=True)
        if not raw or len(raw) > 32000 or len(raw) % 2:
            raise ValueError('invalid audio')
        self.enqueue_audio(raw)
        self.last_use = time.monotonic()

    def enqueue_audio(self, raw):
        try:
            self.input.put_nowait(raw)
        except queue.Full:
            self.stopping.set()
            raise ValueError('preview connection is too slow')

    def claim(self, digest):
        with self.claim_lock:
            if self.stopping.is_set() or self.finished.is_set() or digest not in self.seen or digest in self.claimed:
                raise ValueError('candidate unavailable')
            self.claimed.add(digest)

    def poll(self):
        self.last_use = time.monotonic()
        rows = []
        while len(rows) < 16:
            try:
                rows.append(self.output.get_nowait())
            except queue.Empty:
                break
        return {'events': rows, 'finished': self.finished.is_set()}

    def close(self):
        with self.claim_lock:
            self.stopping.set()
            self.last_use = time.monotonic()

    def candidate(self, event):
        score, seconds, encoded = event.get('quality_score'), event.get('duration_seconds'), event.get('audio')
        if type(score) not in (int, float) or not math.isfinite(score) or not 0 <= score <= 1 or type(seconds) not in (int, float) or not math.isfinite(seconds) or not 6 <= seconds <= 7.01 or not isinstance(encoded, str) or len(encoded) > 310000:
            return
        try:
            data = base64.b64decode(encoded, validate=True)
            with wave.open(io.BytesIO(data), 'rb') as wav:
                if (wav.getnchannels(), wav.getsampwidth(), wav.getframerate(), wav.getcomptype()) != (1, 2, 16000, 'NONE'):
                    return
                frames = wav.getnframes()
                raw = wav.readframes(frames)
                if len(raw) != frames * 2 or abs(frames / 16000 - seconds) > .01 or len(raw) > self.sent:
                    return
        except Exception:
            return
        digest = hashlib.sha256(raw).hexdigest()
        if digest in self.seen:
            return
        if len(self.seen) >= 256:
            self.stopping.set()
            raise ValueError('candidate limit reached')
        self.seen.add(digest)
        self.emit({'type': 'candidate', 'role': event['speaker'], 'quality': score, 'seconds': seconds, 'audio': encoded, 'source': 'service-preview'})

    def receive(self, data):
        if not isinstance(data, str) or len(data) > 1048576:
            raise ValueError('invalid event')
        event = json.loads(data)
        if not isinstance(event, dict):
            raise ValueError('invalid event')
        kind = event.get('type')
        if kind == 'FourHzSpeakerRoster':
            speakers = event.get('speakers')
            if not isinstance(speakers, list) or len(speakers) > 8 or any(not isinstance(x, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,64}', x) for x in speakers):
                raise ValueError('invalid roster')
            self.roster = set(speakers)
            for role in list(self.waiting):
                event = self.waiting.pop(role)
                if role in self.roster:
                    self.candidate(event)
        elif kind == 'FourHzSpeakerPreview':
            role = event.get('speaker')
            if not isinstance(role, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,64}', role):
                raise ValueError('invalid role')
            if role in self.roster:
                self.candidate(event)
            elif len(self.waiting) < 8:
                self.waiting[role] = event
        elif kind in ('Error', 'Termination'):
            raise ValueError('preview service stopped')

    def run(self):
        try:
            with self.connector(self.key) as ws:
                begin = json.loads(ws.recv(timeout=35))
                if not isinstance(begin, dict) or begin.get('type') != 'Begin':
                    raise ValueError('invalid start')
                self.emit({'type': 'ready'})
                while not self.stopping.is_set():
                    if time.monotonic() - self.last_use > 30:
                        raise TimeoutError('session idle')
                    try:
                        chunk = self.input.get_nowait()
                        ws.send(chunk)
                        self.sent += len(chunk)
                    except queue.Empty:
                        pass
                    try:
                        self.receive(ws.recv(timeout=.05))
                    except TimeoutError:
                        pass
                try:
                    ws.send(json.dumps({'type': 'Terminate'}))
                except Exception:
                    pass
        except Exception:
            try:
                self.emit({'type': 'error', 'message': '声音发现已中断，原音频和转写不受影响。'})
            except Exception:
                pass
        finally:
            with self.claim_lock:
                self.key = ''
                self.auto_refs.clear()
                self.finished.set()


class Sessions:
    def __init__(self):
        self.items = {}
        self.lock = threading.Lock()

    def get(self, ident):
        if not isinstance(ident, str):
            raise ValueError('invalid session')
        with self.lock:
            session = self.items.get(ident)
        if session is None:
            raise ValueError('session not found')
        return session

    def close(self, ident):
        session = self.get(ident)
        session.close()
