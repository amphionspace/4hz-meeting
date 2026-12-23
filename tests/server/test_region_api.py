import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch, MagicMock
import server
import speaker_stream


class RegionApiTest(unittest.TestCase):
    """服务地区：每个地区的 Key 分开保存，切换不覆盖另一个；会话进行中不能切换。"""

    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.patches = [patch.object(server, 'KEY_DIR', self.dir), patch.object(speaker_stream, 'ENV_URL', '')]
        for p in self.patches:
            p.start()
        self.before = speaker_stream.ENDPOINT
        server.apply_region()

    def tearDown(self):
        for p in self.patches:
            p.stop()
        speaker_stream.use(self.before)

    def test_defaults_to_mainland_without_a_key(self):
        status = server.region_status()
        self.assertEqual(status['region'], 'cn')
        self.assertFalse(status['configured'])
        self.assertEqual(speaker_stream.ENDPOINT, speaker_stream.REGIONS['cn'])

    def test_keys_are_kept_per_region(self):
        server.store_key('speaker-stream', 'cn-key')
        server.set_region('global')
        self.assertFalse(server.region_status()['configured'])
        server.store_key('speaker-stream', 'global-key')
        self.assertEqual(server.configured_key('speaker-stream'), 'global-key')
        server.set_region('cn')
        self.assertEqual(server.configured_key('speaker-stream'), 'cn-key')
        self.assertEqual(server.region_status()['keys'], {'cn': True, 'global': True, 'custom': False})
        server.apply_region()  # 重启后仍是上次选的地区
        self.assertEqual(speaker_stream.ENDPOINT, speaker_stream.REGIONS['cn'])

    def test_custom_needs_a_valid_url(self):
        with self.assertRaises(ValueError):
            server.set_region('custom', 'https://asr.example.com/x')
        with self.assertRaises(ValueError):
            server.set_region('moon')
        server.set_region('custom', 'wss://asr.example.com/v1/multi-speaker-separation/realtime')
        status = server.region_status()
        self.assertEqual((status['region'], status['custom_url']), ('custom', 'wss://asr.example.com/v1/multi-speaker-separation/realtime'))

    def test_cannot_switch_during_a_meeting(self):
        with patch.object(speaker_stream.sessions, 'busy', MagicMock(return_value=True)):
            with self.assertRaises(server.RegionBusy):
                server.set_region('global')
            server.set_region('cn')  # 同一个地区不算切换
        self.assertEqual(speaker_stream.ENDPOINT, speaker_stream.REGIONS['cn'])

    def test_startup_address_wins_and_locks(self):
        with patch.object(speaker_stream, 'ENV_URL', 'wss://self.example/v1/stream'):
            server.apply_region()
            self.assertEqual(server.region_status()['region'], 'custom')
            self.assertTrue(server.region_status()['locked'])
            with self.assertRaises(ValueError):
                server.set_region('global')


if __name__ == '__main__':
    unittest.main()
