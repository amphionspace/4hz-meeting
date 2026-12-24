#!/bin/sh
# 检查界面文案都有英文：重新提取代码里的可本地化文字，与 Localizable.xcstrings 比对。
# 有中文但缺英文、或已不在代码里的条目会列出来并以非零退出。用法：在 ios/ 下运行 scripts/check-localization.sh
set -e
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
xcodebuild build -project FourHzMeeting.xcodeproj -scheme FourHzMeeting -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath "$work/dd" CODE_SIGNING_ALLOWED=NO SWIFT_EMIT_LOC_STRINGS=YES -quiet
cp FourHzMeeting/Localizable.xcstrings "$work/Localizable.xcstrings"
find "$work/dd" -name '*.stringsdata' ! -path '*Tests*' -print0 | xargs -0 xcrun xcstringstool sync "$work/Localizable.xcstrings" --stringsdata
python3 - "$work/Localizable.xcstrings" <<'PY'
import json, re, sys
strings = json.load(open(sys.argv[1]))["strings"]
missing = [k for k, v in strings.items() if re.search(r"[\u4e00-\u9fff]", k) and "en" not in v.get("localizations", {})]
# 兜底语言是英文：简体中文要显式写一份，否则中文系统会显示英文
nozh = [k for k, v in strings.items()
        if v.get("localizations", {}).get("zh-Hans", {}).get("stringUnit", {}).get("state") != "translated"]
stale = [k for k, v in strings.items() if v.get("extractionState") == "stale"]
for k in missing: print("缺英文：", k)
for k in stale: print("代码里已不用：", k)
for k in nozh: print("缺简体中文：", k)
print(f"共 {len(strings)} 条，缺英文 {len(missing)} 条，缺简体中文 {len(nozh)} 条，已不用 {len(stale)} 条")
sys.exit(1 if missing or stale or nozh else 0)
PY
