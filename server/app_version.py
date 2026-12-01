"""Application version shared by the HTTP service (version.json in the repository root)."""
import json
import re
from pathlib import Path

INFO = json.loads((Path(__file__).resolve().parents[1] / 'version.json').read_text(encoding='utf-8'))
VERSION, BUILD = INFO['version'], INFO['build']
if not re.fullmatch(r'\d+\.\d+\.\d+', VERSION) or not re.fullmatch(r'[1-9]\d{0,3}', BUILD):
    raise ValueError('Invalid application version or build number')
