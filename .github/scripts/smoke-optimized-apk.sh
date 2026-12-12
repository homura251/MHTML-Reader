#!/usr/bin/env bash
set -Eeuo pipefail

package=com.example.mhtmllens
activity="$package/.MainActivity"
report="${SMOKE_REPORT_DIR:-device-smoke-report}"
fixture_title="CI离线目录测试"
fixture_path="/sdcard/Download/ci-extensionless-archive"
decoy_path="/sdcard/Download/ci-not-a-webpage.log"
mkdir -p "$report"
tmp="$(mktemp -d)"

diagnostics() {
  local result=$?
  set +e
  adb logcat -d -b crash > "$report/crash.log"
  adb logcat -d -t 1500 > "$report/logcat.txt"
  adb shell dumpsys activity activities > "$report/activity.txt"
  adb exec-out screencap -p > "$report/final.png"
  printf 'exit_status=%s\n' "$result" > "$report/result.txt"
  rm -rf -- "$tmp"
  return "$result"
}
trap diagnostics EXIT

mapfile -t apks < <(find "${1:?pass the downloaded optimized APK directory}" -type f -name '*.apk')
[[ "${#apks[@]}" == 1 ]]

python3 - "$tmp" "$fixture_title" <<'PY'
import base64
import pathlib
import struct
import sys
import zlib
root, title = pathlib.Path(sys.argv[1]), sys.argv[2]

def chunk(tag, data):
    return struct.pack('!I', len(data)) + tag + data + struct.pack('!I', zlib.crc32(tag + data))

png = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('!2I5B', 32, 32, 8, 2, 0, 0, 0))
png += chunk(b'IDAT', zlib.compress((b'\0' + b'\x42\x5f\x91' * 32) * 32)) + chunk(b'IEND', b'')
pixel = base64.b64encode(png).decode('ascii')
lines = [
    'From: <Saved by Blink>',
    'Snapshot-Content-Location: https://example.org/offline',
    'MIME-Version: 1.0',
    'Content-Type: multipart/related; type="text/html";',
    ' boundary="ci-synthetic-archive"',
    '',
    '--ci-synthetic-archive',
    'Content-Type: text/html; charset=UTF-8',
    'Content-Transfer-Encoding: 8bit',
    'Content-Location: https://example.org/offline',
    '',
    f'<!doctype html><html><head><title>{title}</title></head>',
    '<body><p>离线正文</p><img alt="离线测试图" src="https://example.org/pixel.png"></body></html>',
    '--ci-synthetic-archive',
    'Content-Type: image/png',
    'Content-Transfer-Encoding: base64',
    'Content-Location: https://example.org/pixel.png',
    '',
    pixel,
    '--ci-synthetic-archive--',
    ''
]
(root / 'ci-extensionless-archive').write_bytes('\r\n'.join(lines).encode('utf-8'))
(root / 'ci-not-a-webpage.log').write_text(
    'Diagnostic record; the following line is not a web document:\n'
    '<html><head><title>Decoy page</title></head><body>record</body></html>\n',
    encoding='utf-8'
)
PY

adb wait-for-device
adb shell cmd uimode night no >/dev/null
adb shell mkdir -p /sdcard/Download
adb push "$tmp/ci-extensionless-archive" "$fixture_path"
adb push "$tmp/ci-not-a-webpage.log" "$decoy_path"
adb install "${apks[0]}"
adb shell appops set --uid "$package" MANAGE_EXTERNAL_STORAGE allow
adb shell am force-stop "$package"
adb logcat -c
adb shell am start -W -n "$activity" | tee "$report/launch.txt"
grep -q 'Status: ok' "$report/launch.txt"

ui_state() {
  adb shell rm -f /sdcard/mhtml-ci-window.xml
  adb shell uiautomator dump /sdcard/mhtml-ci-window.xml > "$report/dump.log" 2>&1 &&
    adb exec-out cat /sdcard/mhtml-ci-window.xml > "$report/window.xml"
}

seen_library=false
for _ in $(seq 1 16); do
  if ui_state && grep -Fq "$fixture_title" "$report/window.xml"; then
    seen_library=true
    break
  fi
  sleep 2
done
[[ "$seen_library" == true ]]
cp "$report/window.xml" "$report/library.xml"
grep -Fq '全部 1' "$report/library.xml"
grep -Eq '已检查 ([2-9]|[1-9][0-9]+) 个文件' "$report/library.xml"
if grep -Eq 'ci-not-a-webpage|Decoy page' "$report/library.xml"; then
  echo 'A non-web log was indexed as a page' >&2
  exit 1
fi
adb shell pidof "$package" | tee "$report/pid.txt" | grep -Eq '[0-9]+'
adb exec-out screencap -p > "$report/library-light.png"

read -r tap_x tap_y < <(python3 - "$report/library.xml" "$fixture_title" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET
tree = ET.parse(sys.argv[1])
matches = [node for node in tree.iter('node') if any(sys.argv[2] in node.get(key, '') for key in ('text', 'content-desc'))]
for node in matches:
    bounds = [int(v) for v in re.findall(r'\d+', node.get('bounds', ''))]
    if len(bounds) == 4 and bounds[0] < bounds[2] and bounds[1] < bounds[3]:
        print((bounds[0]+bounds[2])//2, (bounds[1]+bounds[3])//2)
        break
else:
    raise SystemExit('Visible fixture has no actionable screen location')
PY
)
adb shell input tap "$tap_x" "$tap_y"

seen_reader=false
for _ in $(seq 1 12); do
  if ui_state && grep -Fq '阅读设置' "$report/window.xml"; then
    seen_reader=true
    break
  fi
  sleep 2
done
[[ "$seen_reader" == true ]]
cp "$report/window.xml" "$report/reader.xml"
adb exec-out screencap -p > "$report/reader-light.png"
adb shell pidof "$package" | grep -Eq '[0-9]+'
adb logcat -d -b crash > "$report/crash.log"
if grep -Fq "Process: $package," "$report/crash.log"; then
  echo 'The optimized APK crashed during smoke testing' >&2
  exit 1
fi
if adb shell cmd uimode night yes >/dev/null; then
  sleep 2
  adb exec-out screencap -p > "$report/reader-dark.png" || true
fi
printf '%s\n' 'Optimized APK cold launch, archive scan, false-positive check, and reader entry passed.' | tee "$report/checks.txt"
