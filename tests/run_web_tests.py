"""运行浏览器测试 tests/web/*.cjs。用法（在仓库根目录下，用装好依赖的 Python，如 .venv/bin/python）：

  python tests/run_web_tests.py              合并前检查：跑已知失败清单以外的全部测试
  python tests/run_web_tests.py --all        连清单里的也跑；清单里有测试通过了会提示把它删掉
  python tests/run_web_tests.py recording.cjs history.cjs   只跑这几个

自己在空闲端口启动 server/server.py，每一路一个实例，设置目录各用一个临时目录：不碰本机常驻服务，也不读写真实的
密钥和设置。--jobs 路并行（默认 4）。

tests/web/known-failing.txt 列出本来就失败的测试和原因。它们多半要等满 30 秒超时才失败，每次全跑既慢又
没有信息量，所以默认跳过。合并前的要求是：清单以外的测试全部通过。并行时偶尔超时的测试最后会单独重跑一次，重跑
通过的记为「不稳定」，不算失败。
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import queue
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WEB_TESTS = ROOT / 'tests' / 'web'
KNOWN = WEB_TESTS / 'known-failing.txt'
USES_WEBKIT = re.compile(r'\bwebkit\.launch')  # 这些测试要 Playwright 的 WebKit（模拟 Mac 包和鸿蒙的内核）


def known_failing() -> dict[str, str]:
    """清单：每行「测试文件  # 原因」；空行和 # 开头的行是说明。"""
    out = {}
    for line in KNOWN.read_text(encoding='utf-8').splitlines():
        name, _, reason = line.partition('#')
        if name.strip():
            out[name.strip()] = reason.strip()
    return out


def free_port() -> int:
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


class AppServer:
    """server/server.py 的一个实例：空闲端口、临时设置目录。"""

    def __init__(self, logs: Path, index: int):
        self.port, self.settings = free_port(), Path(tempfile.mkdtemp(prefix='fourhz-test-settings-'))
        self.url = f'http://127.0.0.1:{self.port}'
        self.log = open(logs / f'server-{index}.log', 'w')
        env = {**os.environ, 'FOURHZ_PORT': str(self.port), 'FOURHZ_SETTINGS_DIR': str(self.settings),
               'PYTHONDONTWRITEBYTECODE': '1', 'NO_PROXY': '127.0.0.1,localhost'}
        self.proc = subprocess.Popen([sys.executable, 'server/server.py'], cwd=ROOT, env=env, stdout=self.log,
                                     stderr=subprocess.STDOUT)

    def wait(self, timeout: float = 120):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.proc.poll() is not None:
                raise RuntimeError(f'测试服务没有启动，见 {self.log.name}')
            try:
                with urllib.request.urlopen(self.url + '/api/health', timeout=2) as r:
                    return json.load(r)
            except OSError:
                time.sleep(0.5)
        raise RuntimeError(f'测试服务 {timeout:.0f} 秒内没有就绪，见 {self.log.name}')

    def close(self):
        if self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(10)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        self.log.close()
        shutil.rmtree(self.settings, ignore_errors=True)


def node_env() -> dict[str, str]:
    """测试 require('playwright')：没在 tests/web 旁装时，用全局安装的（npm root -g）。"""
    env = dict(os.environ)
    found = subprocess.run(['node', '-e', "require.resolve('playwright')"], cwd=WEB_TESTS, env=env,
                           capture_output=True).returncode == 0
    if not found:
        root = subprocess.run(['npm', 'root', '-g'], capture_output=True, text=True).stdout.strip()
        env['NODE_PATH'] = os.pathsep.join(p for p in (env.get('NODE_PATH', ''), root) if p)
        if subprocess.run(['node', '-e', "require.resolve('playwright')"], cwd=WEB_TESTS, env=env,
                          capture_output=True).returncode != 0:
            sys.exit('找不到 Playwright：npm install -g playwright，再 npx playwright install chromium。')
    return env


def webkit_missing(env: dict) -> bool:
    """本机没装 Playwright 的 WebKit（npx playwright install webkit），也没用 WEBKIT_PATH 指定。"""
    if env.get('WEBKIT_PATH'):
        return False
    probe = "const {webkit}=require('playwright');process.exit(require('fs').existsSync(webkit.executablePath())?0:1)"
    return subprocess.run(['node', '-e', probe], cwd=WEB_TESTS, env=env, capture_output=True).returncode != 0


def run_test(name: str, url: str, env: dict, logs: Path, timeout: float, attempt: int) -> tuple[bool, float]:
    start = time.monotonic()
    with open(logs / f'{name}.{attempt}.log', 'w') as out:
        try:
            ok = subprocess.run(['node', name], cwd=WEB_TESTS, env={**env, 'APP_URL': url}, stdout=out,
                                stderr=subprocess.STDOUT, timeout=timeout).returncode == 0
        except subprocess.TimeoutExpired:
            out.write(f'\n[run_web_tests] {timeout:.0f} 秒内没有结束，已停止\n')
            ok = False
    return ok, time.monotonic() - start


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('tests', nargs='*', help='只跑这些（文件名，如 recording.cjs）')
    parser.add_argument('--all', action='store_true', help='连已知失败清单里的也跑')
    parser.add_argument('--jobs', type=int, default=4, help='并行路数，每路一个服务实例（默认 4）')
    parser.add_argument('--timeout', type=float, default=300, help='单个测试最长秒数（默认 300）')
    parser.add_argument('--logs', type=Path, help='日志目录（默认临时目录，结束时打印位置）')
    args = parser.parse_args()

    known = known_failing()
    everything = sorted(p.name for p in WEB_TESTS.glob('*.cjs'))
    unknown = [t for t in args.tests if t not in everything]
    if unknown:
        sys.exit(f'没有这些测试：{" ".join(unknown)}')
    stale = sorted(set(known) - set(everything))
    if stale:
        print(f'清单里这些测试已经不存在，请从 {KNOWN.name} 删掉：{" ".join(stale)}')
    chosen = args.tests or [t for t in everything if args.all or t not in known]
    logs = args.logs or Path(tempfile.mkdtemp(prefix='fourhz-web-tests-'))
    logs.mkdir(parents=True, exist_ok=True)
    env = node_env()
    # 缺的是本机的浏览器，不是代码的问题：跳过并说明，不算失败，也不进已知失败清单。
    no_webkit = [t for t in chosen if USES_WEBKIT.search((WEB_TESTS / t).read_text(encoding='utf-8'))] \
        if webkit_missing(env) else []
    if no_webkit:
        print(f'本机没装 Playwright 的 WebKit，跳过：{" ".join(no_webkit)}（npx playwright install webkit 后就会跑）')
        chosen = [t for t in chosen if t not in no_webkit]

    servers = [AppServer(logs, i) for i in range(max(1, min(args.jobs, len(chosen))))]
    health: dict = {}
    try:
        for s in servers:
            health = s.wait()
        skipped = len(everything) - len(chosen) - len(no_webkit)
        print(f'{len(chosen)} 个测试，{len(servers)} 路并行' + (f'；跳过已知失败 {skipped} 个' if skipped and not args.tests else ''))
        free: queue.Queue[str] = queue.Queue()
        for s in servers:
            free.put(s.url)

        def one(name: str) -> tuple[str, bool, float]:
            url = free.get()
            try:
                return (name, *run_test(name, url, env, logs, args.timeout, 1))
            finally:
                free.put(url)

        started = time.monotonic()
        results: dict[str, tuple[bool, float]] = {}
        with concurrent.futures.ThreadPoolExecutor(len(servers)) as pool:
            for name, ok, took in pool.map(one, chosen):
                results[name] = (ok, took)
                print(f'{"通过" if ok else "失败"} {name} {took:.0f}s', flush=True)
        # 并行时偶尔超时：失败的单独重跑一次（一次只跑一个），重跑通过的记为不稳定。
        flaky = []
        for name in [n for n, (ok, _) in results.items() if not ok and n not in known]:
            ok, took = run_test(name, servers[0].url, env, logs, args.timeout, 2)
            print(f'重跑 {name}：{"通过（不稳定）" if ok else "仍失败"} {took:.0f}s', flush=True)
            if ok:
                flaky.append(name)
                results[name] = (True, took)
    finally:
        for s in servers:
            s.close()

    failed = [n for n, (ok, _) in results.items() if not ok and n not in known]
    fixed = [n for n, (ok, _) in results.items() if ok and n in known]
    print(f'\n共 {len(results)} 个，用时 {time.monotonic() - started:.0f} 秒；日志在 {logs}')
    if flaky:
        print(f'不稳定（第一次失败、单独重跑通过）：{" ".join(flaky)}')
    if fixed:
        print(f'已知失败清单里这些现在通过了，请从 {KNOWN.name} 删掉：{" ".join(fixed)}')
    if failed:
        print(f'失败：{" ".join(failed)}')
        print('先在 main 上单独跑一下这些测试：main 上也失败、且与这次改动无关的，写进清单并写明原因。')
        return 1
    print('清单以外的测试全部通过。')
    return 0


if __name__ == '__main__':
    sys.exit(main())
