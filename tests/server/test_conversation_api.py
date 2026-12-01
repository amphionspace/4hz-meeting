import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.request import Request, urlopen
from unittest.mock import patch
import server

class Model(BaseHTTPRequestHandler):
    body = None
    def do_POST(self):
        Model.body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        data = json.dumps({'choices':[{'message':{'content':'会议决定下周发布'}}]}).encode()
        self.send_response(200); self.send_header('Content-Length', str(len(data))); self.end_headers(); self.wfile.write(data)
    def log_message(self, *args): pass

class StreamingModel(BaseHTTPRequestHandler):
    body = None
    complete = True
    def do_POST(self):
        StreamingModel.body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        self.send_response(200); self.send_header('Content-Type', 'text/event-stream'); self.end_headers()
        for piece in ('会议', '决定', '下周发布'):
            self.wfile.write(('data: ' + json.dumps({'choices':[{'delta':{'content':piece}}]}, ensure_ascii=False) + '\n\n').encode()); self.wfile.flush()
        if self.complete:
            self.wfile.write(b'data: {"choices":[]}\n\ndata: [DONE]\n\n')
    def log_message(self, *args): pass

class ApiTest(unittest.TestCase):
    def ask(self, handler, extra):
        model = ThreadingHTTPServer(('127.0.0.1',0),handler)
        app = ThreadingHTTPServer(('127.0.0.1',0),server.Handler)
        old_port = server.PORT; server.PORT=app.server_port
        threads = [threading.Thread(target=x.serve_forever,daemon=True) for x in (model,app)]
        for thread in threads: thread.start()
        try:
            body={'endpoint':'http://127.0.0.1:%s/v1' % model.server_port,'model':'local','question':'会议决定了什么','history':[],
                  'excerpts':[{'source':'会议','text':'会议决定下周发布'}],**extra}
            address='http://127.0.0.1:%s' % app.server_port
            request=Request(address+'/api/conversation-answer',data=json.dumps(body).encode(),headers={'Content-Type':'application/json','Origin':address})
            with patch.object(server,'configured_key',return_value=''):
                with urlopen(request,timeout=5) as response: return response.headers.get('Content-Type'), response.read().decode()
        finally:
            app.shutdown();model.shutdown();app.server_close();model.server_close();server.PORT=old_port

    def test_streamed_answer_is_forwarded_piece_by_piece(self):
        kind, raw = self.ask(StreamingModel, {'stream': True})
        lines = [json.loads(line) for line in raw.splitlines()]
        self.assertEqual(kind, 'application/x-ndjson')
        self.assertTrue(StreamingModel.body['stream'])
        self.assertEqual([x['delta'] for x in lines[:-1]], ['会议', '决定', '下周发布'])
        self.assertEqual(lines[-1], {'done': True})

    def test_stream_request_to_service_without_streaming_gets_one_piece(self):
        kind, raw = self.ask(Model, {'stream': True})
        self.assertEqual([json.loads(line) for line in raw.splitlines()], [{'delta': '会议决定下周发布'}, {'done': True}])
        self.assertTrue(Model.body['stream'])

    def test_truncated_stream_ends_with_error(self):
        with patch.object(StreamingModel, 'complete', False):
            _, raw = self.ask(StreamingModel, {'stream': True})
        lines = [json.loads(line) for line in raw.splitlines()]
        self.assertEqual([item['delta'] for item in lines[:-1]], ['会议', '决定', '下周发布'])
        self.assertEqual(lines[-1], {'error': True})

    def test_answer_without_stream_stays_json(self):
        kind, raw = self.ask(Model, {})
        self.assertEqual(json.loads(raw), {'text': '会议决定下周发布'})
        self.assertFalse(Model.body['stream'])

    def test_system_prompt_has_full_time_and_memory_rules(self):
        from datetime import datetime
        from conversation_search import system_prompt
        prompt = system_prompt('杨宁', datetime(2026, 11, 12, 18, 40))
        self.assertTrue(prompt.startswith('现在是 2026年11月12日 周四 18:40（傍晚）。'))
        self.assertIn('只有本次对话里的内容才能说“刚才”', prompt)
        self.assertIn('用户本人是「杨宁」', prompt)

    def test_local_model_flow(self):
        model = ThreadingHTTPServer(('127.0.0.1',0),Model)
        app = ThreadingHTTPServer(('127.0.0.1',0),server.Handler)
        old_port = server.PORT; server.PORT=app.server_port
        threads = [threading.Thread(target=x.serve_forever,daemon=True) for x in (model,app)]
        for thread in threads: thread.start()
        try:
            endpoint='http://127.0.0.1:%s/v1' % model.server_port
            body={'endpoint':endpoint,'model':'local','question':'会议决定了什么','history':[],
                  'excerpts':[{'source':'会议','text':'会议决定下周发布'}]}
            address='http://127.0.0.1:%s' % app.server_port
            request=Request(address+'/api/conversation-answer',data=json.dumps(body).encode(),headers={'Content-Type':'application/json','Origin':address})
            with patch.object(server,'configured_key',return_value=''):
                with urlopen(request,timeout=5) as response: result=json.load(response)
            self.assertEqual(result['text'],'会议决定下周发布')
            self.assertIn('会议决定下周发布',Model.body['messages'][-1]['content'])
        finally:
            app.shutdown();model.shutdown();app.server_close();model.server_close();server.PORT=old_port

if __name__=='__main__': unittest.main()
