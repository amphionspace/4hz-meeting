"""运行后端测试。用法（在仓库根目录）：python tests/run_server_tests.py"""
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'server'))
suite = unittest.defaultTestLoader.discover(str(ROOT / 'tests' / 'server'), pattern='test_*.py', top_level_dir=str(ROOT / 'tests' / 'server'))
sys.exit(0 if unittest.TextTestRunner(verbosity=1).run(suite).wasSuccessful() else 1)
