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
adb install "${apks[0]}"
# sys.boot_completed can precede user emulated-storage FUSE readiness.
storage_ready=false
for _ in $(seq 1 20); do
  if adb shell 'mkdir -p /sdcard/Download && echo ready > /sdcard/Download/.mhtml-ci-probe && rm -f /sdcard/Download/.mhtml-ci-probe' > "$report/storage-ready.log" 2>&1; then
    storage_ready=true
    break
  fi
  sleep 2
done
if [[ "$storage_ready" != true ]]; then
  cat "$report/storage-ready.log" >&2
  echo 'Android public Downloads never became writable after boot' >&2
  exit 1
fi
adb push "$tmp/ci-extensionless-archive" "$fixture_path"
adb push "$tmp/ci-not-a-webpage.log" "$decoy_path"
# A real subfolder exists BEFORE first launch. The cold-start view must still contain one page.
adb shell 'mkdir -p /sdcard/Download/Skip /sdcard/Download/SkipExtra /sdcard/Documents/CI-Pages'
for entry in Download/Skip Download/SkipExtra Documents/CI-Pages; do
  printf '<!doctype html><html><head><meta charset="UTF-8"><title>%s</title></head><body>网页</body></html>\n' "$entry" > "$tmp/nested.html"
  adb push "$tmp/nested.html" "/sdcard/$entry/page.html"
done
# Inspect first launch before granting broad access: there is no empty-directory
# conclusion yet, and browsing one file must remain an option.
adb shell appops set --uid "$package" MANAGE_EXTERNAL_STORAGE deny
adb shell am start -W -n "$activity" > "$report/first-run-launch.txt"
for _ in $(seq 1 12); do
  if adb shell uiautomator dump /sdcard/mhtml-ci-window.xml > /dev/null 2>&1 &&
     adb exec-out cat /sdcard/mhtml-ci-window.xml > "$report/first-run.xml" &&
     grep -Fq '选择网页来源' "$report/first-run.xml"; then break; fi
  sleep 1
done
for label in '设置所有文件访问' '打开文件' '管理文件夹' '选择网页来源'; do
  grep -Fq "$label" "$report/first-run.xml"
done
if grep -Eq '搜索网页|还没有发现离线网页|MHTML 0' "$report/first-run.xml"; then
  echo 'Permission or initial library state was mistaken for filtered results.' >&2
  exit 1
fi
adb exec-out screencap -p > "$report/first-run.png"
adb shell am force-stop "$package"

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
printf '%s\n' 'PASS optimized APK cold launch, archive scan, false-positive check, and reader entry' | tee "$report/checks.txt"

# Additional scenarios use only files and device settings on this disposable emulator.
# No app-side fixture, artificial wait, or debug-only code is injected.
tap_label() {
  local xml="$1" name="$2" tap_x tap_y
  read -r tap_x tap_y < <(python3 - "$xml" "$name" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.argv[1]).iter("node"):
    if not any(sys.argv[2] in (node.get(key) or "") for key in ("text", "content-desc")):
        continue
    bounds = [int(value) for value in re.findall(r"\d+", node.get("bounds", ""))]
    if len(bounds) == 4 and bounds[0] < bounds[2] and bounds[1] < bounds[3]:
        print((bounds[0]+bounds[2])//2, (bounds[1]+bounds[3])//2)
        break
else:
    raise SystemExit(f"No visible control: {sys.argv[2]}")
PY
  )
  adb shell input tap "$tap_x" "$tap_y"
}

library_has() {
  local first="$1" second="$2"
  for _ in $(seq 1 16); do
    if ui_state && grep -Fq "$first" "$report/window.xml" &&
       grep -Fq "$second" "$report/window.xml" &&
       grep -Fq '扫描 Downloads' "$report/window.xml"; then
      return 0
    fi
    sleep 1
  done
  echo "Expected library text not found: $first / $second" >&2
  return 1
}

adb shell input keyevent 4
library_has "$fixture_title" '全部 1'
# Exercise real menu/search state and the reader's layered Back behavior.
wait_for_ui() {
  local label="$1"
  for _ in $(seq 1 10); do
    if ui_state && grep -Fq "$label" "$report/window.xml"; then return 0; fi
    sleep 1
  done
  echo "Missing UI: $label" >&2
  return 1
}
echo 'PASS first launch without broad permission offers folder and single-file access' | tee -a "$report/checks.txt"
tap_label "$report/window.xml" '全部 1'
wait_for_ui '无后缀 1'
tap_label "$report/window.xml" '无后缀 1'
library_has "$fixture_title" '无后缀 1'
tap_label "$report/window.xml" '搜索网页'
adb shell input text extensionless
adb shell input keyevent 66
library_has "$fixture_title" 'extensionless'
tap_label "$report/window.xml" "$fixture_title"
wait_for_ui '页内搜索'
tap_label "$report/window.xml" '页内搜索'
wait_for_ui '上一个'
tap_label "$report/window.xml" '返回'
wait_for_ui '阅读设置'
if grep -Fq '上一个' "$report/window.xml"; then
  echo 'Back did not close in-page search' >&2
  exit 1
fi
adb shell input keyevent 4
library_has 'extensionless' '无后缀 1'
grep -Fq "$fixture_title" "$report/window.xml"
cp "$report/window.xml" "$report/search-restored.xml"
adb exec-out screencap -p > "$report/search-restored.png"
tap_label "$report/window.xml" '无后缀 1'
wait_for_ui 'HTML 0'
tap_label "$report/window.xml" 'HTML 0'
library_has '没有匹配的网页' '清除搜索和筛选'
cp "$report/window.xml" "$report/no-match.xml"
tap_label "$report/window.xml" '清除搜索和筛选'
library_has "$fixture_title" '全部 1'
if grep -Fq '清空搜索' "$report/window.xml"; then exit 1; fi
echo 'PASS close page search before leaving, restore query and filter, recover from no matches' | tee -a "$report/checks.txt"

# A full scan must reach sibling folders and non-Downloads storage.
scan_all() {
  tap_label "$report/window.xml" '扫描全部'
  for _ in $(seq 1 8); do
    if ui_state && grep -Fq '开始扫描' "$report/window.xml"; then break; fi
    sleep 1
  done
  tap_label "$report/window.xml" '开始扫描'
}
scan_all
library_has '全部网页 · 共享存储' '全部 4'
cp "$report/window.xml" "$report/all-sources.xml"
adb exec-out screencap -p > "$report/all-sources.png"
tap_label "$report/window.xml" '管理文件夹'
for _ in $(seq 1 8); do
  if ui_state && grep -Fq '从扫描结果排除' "$report/window.xml"; then break; fi
  sleep 1
done
cp "$report/window.xml" "$report/folder-sheet.xml"
adb exec-out screencap -p > "$report/folder-sheet.png"
read -r skip_x skip_y < <(python3 - "$report/window.xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
rows = [(node.get("content-desc",""), list(map(int, re.findall(r"\d+", node.get("bounds","")))))
        for node in ET.parse(sys.argv[1]).iter("node")]
x1,y1,x2,y2 = next(b for name,b in rows if name.startswith("排除：") and name.endswith("/Download/Skip"))
print((x1+x2)//2, (y1+y2)//2)
PY
)
adb shell input tap "$skip_x" "$skip_y"
library_has 'Downloads · 仅本层' '全部 1'
adb shell am force-stop "$package"
adb shell am start -W -n "$activity" > "$report/relaunch.txt"
library_has 'Downloads · 仅本层' '全部 1'
scan_all
library_has '全部网页 · 共享存储' '全部 3'
cp "$report/window.xml" "$report/excluded-after-restart.xml"
adb shell input keyevent 4
library_has "$fixture_title" '全部 1'
echo 'PASS shallow Downloads, recursive full storage, persisted exclusion, return to Downloads' | tee -a "$report/checks.txt"
# Select a real nested SAF tree through DocumentsUI, not via an app-side test hook.
tap_system_label() {
  local label="$1" tap_x tap_y
  for _ in $(seq 1 10); do
    if ui_state && read -r tap_x tap_y < <(python3 - "$report/window.xml" "$label" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.argv[1]).iter("node"):
    if not any((node.get(attr) or "").strip().casefold()==sys.argv[2].casefold()
               for attr in ["text","content-desc"]):
        continue
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds","")))
    if x1 < x2 and y1 < y2:
        print((x1+x2)//2, (y1+y2)//2)
        break
PY
    ); then
      adb shell input tap "$tap_x" "$tap_y"
      return 0
    fi
    sleep 1
  done
  echo "No visible picker control: $label" >&2
  return 1
}
tap_label "$report/window.xml" '管理文件夹'
tap_system_label '添加文件夹'
for _ in $(seq 1 8); do
  if ui_state; then
    if grep -Fq 'text="SkipExtra"' "$report/window.xml"; then break; fi
    if grep -Fq 'text="Download"' "$report/window.xml" && grep -Fq 'text="Documents"' "$report/window.xml"; then
      tap_system_label 'Download'
      break
    fi
  fi
  sleep 1
done
tap_system_label 'SkipExtra'
tap_system_label 'Use this folder'
tap_system_label 'Allow'
library_has '所选文件夹 · 含子文件夹' '全部 1'
grep -Fq 'Download/SkipExtra' "$report/window.xml"
cp "$report/window.xml" "$report/saf-selected.xml"
adb shell am force-stop "$package"
adb shell am start -W -n "$activity" > "$report/saf-relaunch.txt"
library_has 'Downloads · 仅本层' '全部 1'
tap_label "$report/window.xml" '管理文件夹'
tap_system_label '扫描已选'
library_has '所选文件夹 · 含子文件夹' '全部 1'
grep -Fq 'Download/SkipExtra' "$report/window.xml"
cp "$report/window.xml" "$report/saf-after-restart.xml"
scan_all
library_has '全部网页 · 共享存储' '全部 3'
cp "$report/window.xml" "$report/deduplicated.xml"
adb shell input keyevent 4
library_has "$fixture_title" '全部 1'
echo 'PASS real DocumentsUI tree, persistent grant and raw/SAF de-duplication' | tee -a "$report/checks.txt"
# Keep the persisted tree, but remove the emulator's broad storage grant.
adb shell am force-stop "$package"
adb shell appops set --uid "$package" MANAGE_EXTERNAL_STORAGE deny
adb shell am start -W -n "$activity" > "$report/saf-only-launch.txt"
for _ in $(seq 1 12); do
  if ui_state && grep -Fq '设置所有文件访问' "$report/window.xml" && grep -Fq '扫描全部' "$report/window.xml"; then break; fi
  sleep 1
done
scan_all
for _ in $(seq 1 12); do
  if ui_state && grep -Fq '全部网页 · 仅已授权文件夹' "$report/window.xml" && grep -Fq 'Download/SkipExtra' "$report/window.xml"; then break; fi
  sleep 1
done
grep -Fq '全部网页 · 仅已授权文件夹' "$report/window.xml"
grep -Fq 'Download/SkipExtra' "$report/window.xml"
grep -Fq '全部 1' "$report/window.xml"
cp "$report/window.xml" "$report/saf-only.xml"
echo 'PASS full scan falls back to granted tree without all-files access' | tee -a "$report/checks.txt"
adb shell am force-stop "$package"
adb shell appops set --uid "$package" MANAGE_EXTERNAL_STORAGE allow
adb shell am start -W -n "$activity" > "$report/restore-launch.txt"
library_has "$fixture_title" '全部 1'
adb shell 'rm -f /sdcard/Download/Skip/page.html /sdcard/Download/SkipExtra/page.html /sdcard/Documents/CI-Pages/page.html'
adb shell rm -f "$fixture_path"
printf '<!doctype html><html><head><meta charset="UTF-8"><title>增量新网页</title></head><body>保留中文</body></html>\n' > "$tmp/increment.html"
adb push "$tmp/increment.html" /sdcard/Download/ci-increment.html
# Only the wide scan sees the external A -> B change. Back and a cold launch
# must both reflect it, even though neither one re-scans Downloads.
scan_all
library_has '全部网页 · 共享存储' '全部 1'
grep -Fq '增量新网页' "$report/window.xml"
adb shell input keyevent 4
library_has '增量新网页' '全部 1'
grep -Fq 'Downloads · 仅本层' "$report/window.xml"
cp "$report/window.xml" "$report/wide-then-back.xml"
adb shell am force-stop "$package"
adb shell am start -W -n "$activity" > "$report/wide-then-relaunch.txt"
library_has '增量新网页' '全部 1'
grep -Fq 'Downloads · 仅本层' "$report/window.xml"
cp "$report/window.xml" "$report/wide-then-relaunch.xml"
echo 'PASS full scan refreshes changed Downloads on Back and process restart' | tee -a "$report/checks.txt"
adb push "$tmp/ci-extensionless-archive" "$fixture_path"
tap_label "$report/window.xml" '扫描 Downloads'
library_has "$fixture_title" '全部 2'
adb shell rm -f "$fixture_path"
tap_label "$report/window.xml" '扫描 Downloads'
library_has '增量新网页' '全部 1'
if grep -Fq "$fixture_title" "$report/window.xml" || grep -Eq 'ci-not-a-webpage|Decoy page' "$report/window.xml"; then
  echo 'Incremental rescan retained a removed archive or indexed the decoy' >&2
  exit 1
fi
cp "$report/window.xml" "$report/incremental.xml"
adb exec-out screencap -p > "$report/incremental-light.png"
echo 'PASS incremental add/remove with cached folder state' | tee -a "$report/checks.txt"

adb shell rm -f /sdcard/Download/ci-increment.html "$decoy_path"
[[ -z "$(adb shell 'find /sdcard/Download -type f -print -quit' | tr -d '\r')" ]]
tap_label "$report/window.xml" '扫描 Downloads'
library_has '还没有发现离线网页' '0 个离线网页'
if grep -Eq '搜索网页|无后缀 0|筛选网页' "$report/window.xml"; then
  echo 'Empty library must not show inactive search controls' >&2
  exit 1
fi
grep -Fq '打开一个文件' "$report/window.xml"
cp "$report/window.xml" "$report/empty.xml"
adb exec-out screencap -p > "$report/empty-light.png"
echo 'PASS explicit empty-directory rescan clears old entries' | tee -a "$report/checks.txt"

# A fast runner can finish 800 small files in just one partial frame. Use a
# real larger workload, not an app delay or a weaker wave assertion.
# Same-size non-HTML files never change the app's parsing or timing behavior.
python3 - "$tmp/progress-fixtures.tar.gz" <<'PY'
import io, sys, tarfile
body = b'Ordinary text, not a website.\n' + b'x' * 4070
with tarfile.open(sys.argv[1], 'w:gz') as archive:
    for index in range(3200):
        info = tarfile.TarInfo(f'ci-progress-{index:05d}.txt')
        info.size = len(body)
        archive.addfile(info, io.BytesIO(body))
PY
adb push "$tmp/progress-fixtures.tar.gz" /data/local/tmp/mhtml-progress-fixtures.tar.gz
adb shell 'tar -xzf /data/local/tmp/mhtml-progress-fixtures.tar.gz -C /sdcard/Download'
adb shell settings put global animator_duration_scale 1
adb shell settings put global transition_animation_scale 1
adb shell settings put global window_animation_scale 1
# Take control coordinates from the real accessibility hierarchy before recording.
library_has '还没有发现离线网页' '0 个离线网页'
cp "$report/window.xml" "$report/progress-start.xml"
adb shell rm -f /sdcard/mhtml-progress.mp4
adb shell screenrecord --size 540x960 --bit-rate 8000000 --time-limit 38 /sdcard/mhtml-progress.mp4 > "$report/screenrecord.log" 2>&1 &
recording=$!
sleep 1
tap_label "$report/progress-start.xml" '扫描 Downloads'
wait "$recording"
adb pull /sdcard/mhtml-progress.mp4 "$report/progress-scan.mp4"
visual_ok=false
if python3 .github/scripts/assert-scan-progress-frame.py "$report/progress-scan.mp4" "$report/progress-start.xml" "$report"; then
  visual_ok=true
  echo 'PASS observed an unfilled straight discovery track and an intermediate wave with a straight remainder' | tee -a "$report/checks.txt"
else
  echo 'FAIL could not prove both scan progress shapes from the device recording' | tee -a "$report/checks.txt"
fi
library_has '已检查 3200 个文件' '0 个离线网页'
cp "$report/window.xml" "$report/large-complete.xml"
echo 'PASS scanned all 3200 ordinary files without indexing them' | tee -a "$report/checks.txt"

# Simulate Android's reduced-motion setting and verify that the same optimized
# APK still handles a real scan and reader entry in night mode. These checks
# establish behavior, not a pixel comparison of the reduced-motion bar.
adb shell settings put global animator_duration_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global window_animation_scale 0
adb shell cmd uimode night yes >/dev/null
adb shell 'rm -f /sdcard/Download/ci-progress-*.txt'
adb push "$tmp/ci-extensionless-archive" "$fixture_path"
library_has '还没有发现离线网页' '0 个离线网页'
tap_label "$report/window.xml" '扫描 Downloads'
library_has "$fixture_title" '全部 1'
cp "$report/window.xml" "$report/night-reduced-motion-library.xml"
adb exec-out screencap -p > "$report/night-reduced-motion-library.png"
tap_label "$report/window.xml" "$fixture_title"
for _ in $(seq 1 12); do
  if ui_state && grep -Fq '阅读设置' "$report/window.xml"; then break; fi
  sleep 1
done
grep -Fq '阅读设置' "$report/window.xml"
adb exec-out screencap -p > "$report/night-reduced-motion-reader.png"
adb shell pidof "$package" | grep -Eq '[0-9]+'
adb logcat -d -b crash > "$report/crash.log"
if grep -Fq "Process: $package," "$report/crash.log"; then
  echo 'The optimized APK crashed during dark/reduced-motion testing' >&2
  exit 1
fi
echo 'PASS dark + reduced-motion scan and reader entry' | tee -a "$report/checks.txt"

# Several screens of real files: returning from an article keeps the same page in view.
adb shell input keyevent 4
library_has "$fixture_title" '全部 1'
for n in $(seq -w 1 14); do
  printf '<!doctype html><html><head><title>CI-Journey-%s</title></head><body>reader</body></html>\n' "$n" > "$tmp/scroll.html"
  adb push "$tmp/scroll.html" "/sdcard/Download/journey-$n.html" > /dev/null
done
tap_label "$report/window.xml" '扫描 Downloads'
library_has '全部 15' '15 个离线网页'
read -r width height < <(adb shell wm size | sed -nE 's/.*: ([0-9]+)x([0-9]+).*/\1 \2/p' | tail -1)
adb shell input swipe "$((width/2))" "$((height*8/10))" "$((width/2))" "$((height*2/10))" 350
wait_for_ui 'CI-Journey-'
cp "$report/window.xml" "$report/before-scroll-open.xml"
mid_article=$(python3 - "$report/window.xml" "$height" <<'PY'
import re, sys, xml.etree.ElementTree as ET
rows = {}
for n in ET.parse(sys.argv[1]).iter('node'):
    t = n.get('text', '')
    if re.fullmatch(r'CI-Journey-\d+', t):
        left, top, right, bottom = map(int, re.findall(r'\d+', n.get('bounds', '')))
        if right > left and bottom > top:
            rows[t] = abs((bottom + top) / 2 - int(sys.argv[2]) / 2)
assert rows
print(min(rows, key=rows.get))
PY
)
tap_label "$report/window.xml" "$mid_article"
wait_for_ui '阅读设置'
adb shell input keyevent 4
wait_for_ui "$mid_article"
cp "$report/window.xml" "$report/scroll-restored.xml"
if grep -Fq '扫描 Downloads' "$report/window.xml"; then
  echo 'The article list jumped back to its summary' >&2
  exit 1
fi
echo 'PASS return from an article retains the scrolled library position' | tee -a "$report/checks.txt"

# Android Settings renders the installed APK's adaptive icon without any test-only
# icon resources. Capture in the ordinary system UI under both color schemes.
for color_mode in night day; do
  if [[ "$color_mode" == night ]]; then night_value=yes; else night_value=no; fi
  adb shell cmd uimode night "$night_value" >/dev/null
  adb shell am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d "package:$package" > "$report/icon-settings-$color_mode.txt"
  grep -q 'Status: ok' "$report/icon-settings-$color_mode.txt"
  icon_screen=false
  for _ in $(seq 1 6); do
    if ui_state && grep -Fq 'MHTML Reader' "$report/window.xml"; then
      icon_screen=true
      break
    fi
    sleep 1
  done
  [[ "$icon_screen" == true ]]
  cp "$report/window.xml" "$report/icon-settings-$color_mode.xml"
  adb exec-out screencap -p > "$report/icon-settings-$color_mode.png"
done
echo 'PASS installed app information and adaptive-icon screen captured in day and night' | tee -a "$report/checks.txt"

[[ "$visual_ok" == true ]]
