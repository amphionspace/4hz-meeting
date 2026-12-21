"""本机服务：提供网页、保管 API key，并把网页的会议音频中转给多人会议转写服务。

浏览器里的 WebSocket 不能带鉴权头，也不该让页面拿到 key，所以网页通过本机的 /api/speaker-stream 收发，
由这里连接转写服务（speaker_stream.py）。可选的大模型（认姓名、修错字）也在这里保管 key。

默认只监听 127.0.0.1，并校验 Host / Origin，只接受本机页面的请求。
"""
import json
import hashlib
import itertools
import os
import tempfile
import time
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

import app_version
import conversation_search
import paths
import speaker_stream

PROCESS_START = time.perf_counter()
SERVER_READY_MS = None
PORT = int(os.environ.get('FOURHZ_PORT', '18765'))
KEY_DIR = Path(os.environ.get('FOURHZ_SETTINGS_DIR', str(Path.home() / '.4hz-meeting'))) / 'keys'
STATIC_TYPES = {'.html', '.js', '.mjs', '.css', '.json', '.svg', '.png', '.jpg', '.jpeg', '.webp', '.ico', '.icns', '.woff', '.woff2', '.wav', '.mp3'}
# 请求体上限：会议音频分块和已知的人的注册音频走 /api/speaker-stream，其余都是短 JSON。
BODY_LIMITS = {'/api/speaker-stream': 30_000_000, '/api/conversation-answer': 180_000, '/api/conversation-key': 8192}


def key_path(service):
    if service == 'speaker-stream' and speaker_stream.REALTIME:
        return KEY_DIR / custom_key_name(speaker_stream.ENDPOINT)
    return KEY_DIR / service


def configured_key(service):
    try:
        return key_path(service).read_text(encoding='utf-8').strip()
    except FileNotFoundError:
        pass
    if service == 'speaker-stream':
        env = os.environ.get('FOURHZ_STREAM_KEY', '').strip()
        if env or speaker_stream.REALTIME:
            return env
        try:
            return Path(__file__).with_name('speaker-stream.key').read_text(encoding='utf-8').strip()
        except FileNotFoundError:
            pass
    return ''


def custom_key_name(endpoint):
    return 'custom-' + hashlib.sha256(endpoint.encode('utf-8')).hexdigest()


def conversation_key(endpoint, model):
    """为这个大模型地址保存的 key。"""
    return configured_key(custom_key_name(endpoint))


def store_key(service, key):
    KEY_DIR.mkdir(mode=0o700, parents=True, exist_ok=True)
    os.chmod(KEY_DIR, 0o700)
    fd, temporary = tempfile.mkstemp(prefix='.credential-', dir=KEY_DIR)
    try:
        with os.fdopen(fd, 'w', encoding='utf-8') as handle:
            handle.write(key)
        os.replace(temporary, key_path(service))
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def valid_secret(value):
    return isinstance(value, str) and value and len(value) <= 4096 and not any(ord(c) <= 32 for c in value)


def static_file(path):
    """web/ 下的公开文件：不含隐藏文件、不能跳出目录、只限常见前端文件类型。返回文件路径或 None。"""
    parts = ['index.html'] if path == '/' else path.lstrip('/').split('/')
    if any(not part or part.startswith('.') or part == '..' for part in parts) or Path(parts[-1]).suffix.lower() not in STATIC_TYPES:
        return None
    target = paths.WEB.joinpath(*parts)
    try:
        target.resolve().relative_to(paths.WEB.resolve())
    except ValueError:
        return None
    return target if target.is_file() else None


class Handler(SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=str(paths.WEB), **kwargs)

    def local_host(self):
        return self.headers.get('Host', '') in (f'localhost:{PORT}', f'127.0.0.1:{PORT}')

    def translate_path(self, path):
        found = static_file(urlsplit(path).path)
        return str(found) if found else super().translate_path(path)

    def log_request(self, code='-', size='-'):
        if code == 200 and self.path == '/api/speaker-stream':
            return
        super().log_request(code, size)

    def end_headers(self):
        if self.command == 'GET':
            self.send_header('Cache-Control', 'no-store')
        super().end_headers()

    def respond_json(self, payload):
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        path = urlsplit(self.path).path
        if path in ('/api/health', '/api/conversation-default') and not self.local_host():
            self.send_error(403)
            return
        if path == '/api/health':
            self.respond_json({'server_ready_ms': SERVER_READY_MS, 'version': app_version.VERSION})
            return
        if path == '/api/conversation-default':
            config = conversation_search.saved_profile(KEY_DIR / 'conversation-profile')
            self.respond_json({'configured': bool(config), **({'endpoint': config['endpoint'], 'model': config['model'], 'saved': True} if config else {})})
            return
        if path == '/version.json':
            self.respond_json(app_version.INFO)
            return
        if not static_file(path):
            self.send_error(404)
            return
        super().do_GET()

    def do_POST(self):
        if self.path not in BODY_LIMITS:
            self.send_error(404)
            return
        host = self.headers.get('Host', '')
        if not self.local_host() or self.headers.get('Origin', '') != f'http://{host}':
            self.send_error(403)
            return
        try:
            length = int(self.headers.get('Content-Length', '0'))
            if length < 0 or length > BODY_LIMITS[self.path]:
                self.send_error(400)
                return
            payload = json.loads(self.rfile.read(length)) if length else {}
            if not isinstance(payload, dict):
                raise ValueError('invalid request')
            if self.path == '/api/speaker-stream':
                self.speaker_stream(payload)
            elif self.path == '/api/conversation-key':
                self.conversation_key(payload)
            else:
                self.conversation_answer(payload)
        except (ValueError, TypeError, KeyError):
            self.send_error(400)
        except Exception:
            self.send_error(502)

    def speaker_stream(self, payload):
        action = payload.get('action')
        if action == 'key':
            if not valid_secret(payload.get('key')):
                raise ValueError('invalid key')
            store_key('speaker-stream', payload['key'])
            self.respond_json({'saved': True})
            return
        if action == 'status':
            self.respond_json({'configured': bool(configured_key('speaker-stream'))})
            return
        if action == 'start':
            key = configured_key('speaker-stream')
            if not key:
                self.send_error(503, 'Configure speaker-enroll API key')
                return
            # 转写服务本身不带大模型：页面开启了「自动认名字」时，把用户自己的大模型交给它（失败不影响转写）。
            llm, llm_state, settings = None, 'none', payload.get('llm')
            if not speaker_stream.REALTIME and isinstance(settings, dict) and settings.get('endpoint') and settings.get('model'):
                try:
                    endpoint = conversation_search.endpoint(settings['endpoint'])
                    llm = speaker_stream.llm_message(endpoint, settings['model'], conversation_key(endpoint, settings['model']))
                    llm_state = 'sent' if llm else 'unreachable'
                except ValueError:
                    llm_state = 'unreachable'
            ident = speaker_stream.sessions.start(key, speaker_stream.known_message(payload.get('known', [])), llm, speaker_limit=payload.get('speaker_limit'))
            self.respond_json({'session': ident, 'llm': llm_state})
            return
        session = speaker_stream.sessions.get(payload.get('session'))
        if action == 'chunk':
            try:
                session.append(payload.get('audio'))
            except speaker_stream.queue.Full:
                self.send_error(429, 'Audio queue busy')
                return
        elif action in ('confirm_known', 'reject_known'):
            session.answer(action, payload.get('speaker'), payload.get('known'))
        elif action == 'hotwords':
            session.hotwords(payload.get('hotwords'))
        elif action == 'merge':  # 页面上把两个人合并成一个
            session.merge(payload.get('from_speaker'), payload.get('into_speaker'))
        elif action == 'speaker':  # 页面移除 / 加回说话人：让出或重新占用人数上限的名额
            applied = session.speaker_visibility(payload.get('speaker'), payload.get('removed'))
            self.respond_json({'ok': applied, **({} if applied else {'full': True})})
            return
        elif action == 'stop':
            session.close()
        elif action == 'abort':  # 重连前丢弃旧会话，立即释放名额
            speaker_stream.sessions.abort(payload.get('session'))
        elif action == 'poll':
            self.respond_json(session.poll())
            return
        else:
            raise ValueError('invalid action')
        self.respond_json({'ok': True})

    def conversation_key(self, payload):
        endpoint = conversation_search.endpoint(payload.get('endpoint'))
        key = payload.get('key')
        model = conversation_search.model_name(payload['model']) if 'model' in payload else None
        if key is None and model is None or key is not None and not valid_secret(key):
            raise ValueError('invalid credential')
        if key is not None:
            store_key(custom_key_name(endpoint), key)
        if model is not None:
            store_key('conversation-profile', json.dumps({'endpoint': endpoint, 'model': model}, ensure_ascii=False))
        self.respond_json({'saved': True})

    def conversation_answer(self, payload):
        stream = payload.get('stream') is True
        try:
            endpoint = conversation_search.endpoint(payload.get('endpoint'))
            key = conversation_key(endpoint, payload.get('model'))
            if stream:
                parts = conversation_search.answer_stream(payload, key)
                first = next(parts)
            else:
                result = conversation_search.answer(payload, key)
        except Exception:
            self.send_error(502, 'Conversation service unavailable')
            return
        if not stream:
            self.respond_json({'text': result})
            return
        # 边生成边转发：每行一个 JSON（{"delta"} 若干、最后 {"done"}；中途出错为 {"error"}），连接关闭即结束。
        self.send_response(200)
        self.send_header('Content-Type', 'application/x-ndjson')
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        try:
            for part in itertools.chain([first], parts):
                self.wfile.write((json.dumps({'delta': part}, ensure_ascii=False) + '\n').encode())
                self.wfile.flush()
            end = {'done': True}
        except Exception:
            end = {'error': True}
        finally:
            parts.close()
        try:
            self.wfile.write((json.dumps(end) + '\n').encode())
        except OSError:
            pass
        self.close_connection = True


def main(on_ready=None):
    global SERVER_READY_MS
    os.chdir(paths.APP)
    # 浏览器一次并发请求十几个脚本：默认的监听队列（5）会在机器忙时被挤满，多出来的连接被重置、脚本没加载。
    ThreadingHTTPServer.request_queue_size = 128
    ThreadingHTTPServer.daemon_threads = True
    server = ThreadingHTTPServer(('127.0.0.1', PORT), Handler)
    SERVER_READY_MS = round((time.perf_counter() - PROCESS_START) * 1000)
    print(f'4Hz Meeting: http://127.0.0.1:{PORT}/', flush=True)
    if on_ready:
        on_ready()
    server.serve_forever()


if __name__ == '__main__':
    main()
