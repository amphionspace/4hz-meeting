import json
import unittest
from unittest.mock import patch
import conversation_search

class Response:
    def __enter__(self): return self
    def __exit__(self, *args): pass
    def read(self, n): return json.dumps({'choices':[{'message':{'content':'找到记录'}}]}).encode()

class SearchTest(unittest.TestCase):
    def test_endpoint_rules(self):
        self.assertEqual(conversation_search.endpoint('http://127.0.0.1:11434/v1/'), 'http://127.0.0.1:11434/v1')
        for value in ('http://example.com/v1', 'https://user:pass@example.com', 'http://127.0.0.1/v1?key=x'):
            with self.assertRaises(ValueError): conversation_search.endpoint(value)

    def test_greeting_has_no_empty_memory_context(self):
        payload={'endpoint':'http://127.0.0.1:11434/v1','model':'local','question':'你好呀','history':[],'excerpts':[]}
        with patch('conversation_search.build_opener') as build:
            build.return_value.open.return_value=Response()
            conversation_search.answer(payload,'')
            request=build.return_value.open.call_args.args[0]
            self.assertEqual(json.loads(request.data)['messages'][-1]['content'],'你好呀')

    def test_model_request_contains_recording_and_no_audio(self):
        payload={'endpoint':'http://127.0.0.1:11434/v1','model':'local','question':'说了什么','history':[],
                 'excerpts':[{'source':'会议','text':'明天见'}]}
        with patch('conversation_search.build_opener') as build:
            build.return_value.open.return_value=Response()
            self.assertEqual(conversation_search.answer(payload,''),'找到记录')
            request=build.return_value.open.call_args.args[0]
            self.assertEqual(request.full_url,'http://127.0.0.1:11434/v1/chat/completions')
            body=json.loads(request.data)
            self.assertIn('明天见',body['messages'][-1]['content'])
            self.assertNotIn('audio',str(body))

    def test_extract_task_uses_neutral_prompt(self):
        payload = {'endpoint': 'https://llm.example.com/v1', 'model': 'example-model', 'task': 'extract',
                   'question': '只返回 JSON 数组', 'history': [], 'excerpts': [{'source': '第 1–1 行', 'text': '[1] 说话人1：我是王凯'}]}
        with patch('conversation_search.build_opener') as build:
            build.return_value.open.return_value = Response()
            conversation_search.answer(payload, 'test-credential')
            body = json.loads(build.return_value.open.call_args.args[0].data)
            self.assertEqual(body['temperature'], 0)
            self.assertEqual(body['messages'][0]['content'], conversation_search.EXTRACT_PROMPT)
            self.assertTrue(body['messages'][-1]['content'].startswith('资料原文：\n[1] 说话人1：我是王凯'))
            self.assertNotIn('历史记忆', body['messages'][-1]['content'])

    def test_unknown_task_is_rejected(self):
        payload = {'endpoint': 'https://example.com/v1', 'model': 'test', 'task': 'other', 'question': '你好', 'history': [], 'excerpts': []}
        with self.assertRaises(ValueError):
            conversation_search.answer(payload, '')

    def test_truncated_answer_is_rejected(self):
        payload = {'endpoint': 'https://example.com/v1', 'model': 'test',
                   'question': '提取摘要', 'history': [], 'excerpts': []}
        with patch('conversation_search.build_opener') as build:
            response = build.return_value.open.return_value.__enter__.return_value
            response.read.return_value = b'{"choices":[{"finish_reason":"length","message":{"content":"partial"}}]}'
            with self.assertRaisesRegex(ValueError, '未完整返回'):
                conversation_search.answer(payload, '')

if __name__ == '__main__': unittest.main()
