"""应用目录约定：源码运行时根目录是仓库根目录，web/ 整目录作为静态文件根目录。"""
from pathlib import Path

APP = Path(__file__).resolve().parents[1]
WEB = APP / 'web'
