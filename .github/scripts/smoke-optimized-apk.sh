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

# All fixtures live on the disposable Android 35 emulator, never in the app.
# The direct siblings deliberately share a prefix; only one will be excluded.
adb shell 'mkdir -p /sdcard/Download/Skip /sdcard/Download/SkipExtra/GrantedChild /sdcard/Documents/CI-Pages'
add_page() {
  printf '<!doctype html><html><head><meta charset="UTF-8"><title>%s</title></head><body>网页</body></html>\n' "$2" > "$tmp/page.html"
  adb push "$tmp/page.html" "/sdcard/$1/page.html"
}
add_page Download/Skip LocalArticle
add_page Download/SkipExtra/GrantedChild SiblingArticle
add_page Documents/CI-Pages ExternalArticle

# UI text and accessibility descriptions are matched as whole labels. A
# substring lookup would tap SkipExtra for Skip or the exclusion icon for a row.
window="$report/window.xml"
ui_labels() {
  python3 - "$window" "$@" <<'PY'
import re, sys, xml.etree.ElementTree as ET

try:
    nodes = list(ET.parse(sys.argv[1]).iter("node"))
except ET.ParseError:
    sys.exit(1)  # The foreground window changed during the dump.
labels = {}
for node in nodes:
    bounds = list(map(int, re.findall(r"\d+", node.get("bounds", ""))))
    if len(bounds) != 4 or bounds[0] >= bounds[2] or bounds[1] >= bounds[3]:
        continue
    for attr in ("text", "content-desc"):
        name = node.get(attr, "").strip().casefold()
        if name:
            labels.setdefault(name, bounds)
if sys.argv[2] == "center":
    bounds = labels.get(sys.argv[3].casefold())
    if not bounds:
        sys.exit(1)
    left, top, right, bottom = bounds
    print((left + right) // 2, (top + bottom) // 2)
else:
    for expected in sys.argv[3:]:
        absent = expected.startswith("!")
        present = expected.removeprefix("!").casefold() in labels
        if present == absent:
            sys.exit(1)
PY
}

tap() {
  local x y
  if ! read -r x y < <(ui_labels center "$1"); then
    echo "No visible control: $1" >&2
    return 1
  fi
  adb shell input tap "$x" "$y"
}

ui_state() {
  adb shell rm -f /sdcard/mhtml-ci-window.xml || return 1
  adb shell uiautomator dump /sdcard/mhtml-ci-window.xml > "$report/dump.log" 2>&1 || return 1
  adb exec-out cat /sdcard/mhtml-ci-window.xml > "$window" || return 1
  # Pixel Launcher can ANR during emulator boot. Never acknowledge a Reader ANR.
  if grep -Fq "Pixel Launcher isn't responding" "$window" && grep -Fq 'package="android"' "$window"; then
    cp "$window" "$report/launcher-anr.xml"
    tap 'Wait' || return 1
    return 1
  fi
  if grep -Fq "MHTML Reader isn't responding" "$window"; then
    echo 'MHTML Reader is not responding' >&2
    exit 1
  fi
}

expect() {
  local attempt
  for attempt in $(seq 1 12); do
    if ui_state && ui_labels check "$@"; then return 0; fi
    sleep 1
  done
  echo "Expected foreground labels (prefix ! means absent): $*" >&2
  return 1
}

capture() {
  cp "$window" "$report/$1.xml"
  adb exec-out screencap -p > "$report/$1.png"
}

launch() {
  adb shell am force-stop "$package"
  adb shell appops set --uid "$package" MANAGE_EXTERNAL_STORAGE "$1"
  adb shell am start -W -n "$activity" > "$report/$2.txt"
  grep -q 'Status: ok' "$report/$2.txt"
}

folder() {
  local title="$1" dirs="$2" pages="$3"
  shift 3
  expect "$title" "文件夹 $dirs · 本层网页 $pages" '刷新当前目录' '!取消扫描' "$@"
}

scan_all() {
  tap '扫描全部'
  expect '开始扫描'
  tap '开始扫描'
  local total="$1"
  shift
  expect '全部网页' "已找到 $total 个网页" '!取消扫描' "$@"
}

adb logcat -c
launch deny first-run-launch
expect '选择网页来源' '设置所有文件访问' '选择文件夹' '打开文件' '!还没有发现离线网页' "!$fixture_title"
capture first-run
echo 'PASS first launch offers limited folder and single-file access without a false empty state' | tee "$report/checks.txt"

# No refresh, broad scan, or folder picker is used on the first trip down the tree.
launch allow launch
folder Downloads 2 1 Skip SkipExtra "$fixture_title" '已检查 2 个文件' '管理文件夹' '搜索网页' \
  '!LocalArticle' '!SiblingArticle' '!ExternalArticle' '!GrantedChild' '!Decoy page' '!ci-not-a-webpage.log'
adb shell pidof "$package" | tee "$report/pid.txt" | grep -Eq '[0-9]+'
capture library-light
cp "$window" "$report/library.xml"
# Created AFTER Downloads is visible, so a pre-built recursive index cannot pass.
adb shell mkdir -p /sdcard/Download/Skip/Deep
add_page Download/Skip/Deep DeepArticle
tap Skip
folder Skip 1 1 Deep LocalArticle '返回上一级' '!DeepArticle' '!SkipExtra' "!$fixture_title"
capture opened-child
tap Deep
folder Deep 0 1 DeepArticle '!LocalArticle' '!SiblingArticle'
capture opened-grandchild
adb shell input keyevent 4
folder Skip 1 1 Deep LocalArticle '!DeepArticle'
capture back-to-child
tap '返回上一级'
folder Downloads 2 1 Skip SkipExtra "$fixture_title" '!LocalArticle' '!DeepArticle'
capture back-to-downloads
echo 'PASS Downloads → child → newly added grandchild and both Back controls with no manual scans' | tee -a "$report/checks.txt"

tap "$fixture_title"
expect '阅读设置'
capture reader-light
cp "$window" "$report/reader.xml"
adb shell input keyevent 4
folder Downloads 2 1 Skip SkipExtra "$fixture_title"
echo 'PASS automatic shallow scan, extensionless archive, decoy rejection and reader return' | tee -a "$report/checks.txt"

# Enter near the end of a long list. The child has no content, and returning
# must restore the scrolled parent, not merely the same toolbar title.
adb shell 'for n in $(seq 11 40); do mkdir -p "/sdcard/Download/Skip/Long/Row$n"; done'
tap Skip
folder Skip 2 1 Long Deep
tap Long
folder Long 30 0 Row11 '!Row40'
for _ in $(seq 1 6); do
  adb shell input swipe 530 1530 530 450 280
done
expect Row39 Row40 '!Row11'
capture scrolled-parent
tap Row39
folder Row39 0 0 '还没有发现离线网页'
adb shell input keyevent 4
expect Long Row39 Row40 '!Row11'
capture restored-scroll
tap '返回上一级'
folder Skip 2 1 Long Deep
tap '返回上一级'
folder Downloads 2 1 Skip SkipExtra
adb shell 'for n in $(seq 11 40); do rmdir "/sdcard/Download/Skip/Long/Row$n"; done; rmdir /sdcard/Download/Skip/Long'
echo 'PASS empty child and scroll restoration deep in a 30-folder list' | tee -a "$report/checks.txt"

# A full-device scan is optional. Starting it inside a child must not lose that
# child's place in the directory stack when the flat results are dismissed.
tap Skip
folder Skip 1 1 Deep LocalArticle
scan_all 5 DeepArticle ExternalArticle
capture all-sources
adb shell input keyevent 4
folder Skip 1 1 Deep LocalArticle '!DeepArticle' '!ExternalArticle'
capture back-from-full
adb shell input keyevent 4
folder Downloads 2 1 Skip SkipExtra "$fixture_title"
tap '排除：Skip'
folder Downloads 1 1 SkipExtra "$fixture_title" '!Skip' '!排除：Skip'
capture excluded
launch allow relaunch
folder Downloads 1 1 SkipExtra "$fixture_title" '!Skip' '!排除：Skip'
scan_all 3 ExternalArticle SiblingArticle '!LocalArticle' '!DeepArticle'
capture excluded-after-restart
adb shell input keyevent 4
folder Downloads 1 1 SkipExtra "$fixture_title" '!Skip'
echo 'PASS optional full scan, return to nested folder and durable subtree exclusion without prefix collisions' | tee -a "$report/checks.txt"

# A folder containing only a subfolder is navigable, not an empty result.
verify_parent() {
  folder SkipExtra 1 0 GrantedChild '!SiblingArticle' '!还没有发现离线网页'
}
verify_leaf() {
  tap GrantedChild
  folder GrantedChild 0 1 SiblingArticle '!LocalArticle' '!DeepArticle' "!$fixture_title"
}
tap SkipExtra
verify_parent
capture folders-only
verify_leaf
adb shell input keyevent 4
verify_parent
adb shell input keyevent 4
folder Downloads 1 1 SkipExtra "$fixture_title" '!Skip'
echo 'PASS directory-only level and sibling navigation with an excluded same-prefix folder' | tee -a "$report/checks.txt"

# Exercise a real tree grant through DocumentsUI. On a fresh emulator the
# picker starts at either the shared volume or its Download directory.
tap '管理文件夹'
expect '添加文件夹' '排除文件夹' '打开文件' '取消排除：Skip'
capture folder-sheet
tap '添加文件夹'
for _ in $(seq 1 10); do
  if ui_state && grep -Fq '.documentsui"' "$window"; then
    if ui_labels check SkipExtra; then break; fi
    if ui_labels check Download Documents; then
      tap Download
      break
    fi
  fi
  sleep 1
done
expect SkipExtra '!管理文件夹'
tap SkipExtra
expect GrantedChild 'Use this folder'
tap 'Use this folder'
expect Allow
tap Allow
verify_parent
capture saf-selected
verify_leaf
capture saf-child
launch allow saf-relaunch
folder Downloads 1 1 SkipExtra "$fixture_title" '!Skip'
tap '管理文件夹'
expect '打开：SkipExtra' '取消排除：Skip'
capture persisted-folders
tap '打开：SkipExtra'
verify_parent
scan_all 3 ExternalArticle SiblingArticle '!LocalArticle' '!DeepArticle'
capture deduplicated
echo 'PASS DocumentsUI, direct selection, child browsing, persistent reopening and raw/SAF deduplication' | tee -a "$report/checks.txt"

# With the broad grant revoked, no stale Downloads page or arbitrary sibling
# should remain. Browsing the one authorized tree must not need a full scan.
launch deny saf-only-launch
expect '已授权文件夹' SkipExtra '!Downloads' '!Skip' "!$fixture_title" '!ExternalArticle' '!取消扫描'
capture saf-only-home
tap SkipExtra
verify_parent
verify_leaf
capture saf-only-child
scan_all 1 SiblingArticle "!$fixture_title" '!ExternalArticle'
capture saf-only
echo 'PASS permission downgrade hides inaccessible pages; browsing and full scan stay in the granted tree' | tee -a "$report/checks.txt"

launch allow restore-launch
folder Downloads 1 1 SkipExtra "$fixture_title" '!Skip'
# Remove only the files and directories this script created on the emulator.
adb shell 'rm -f /sdcard/Download/Skip/Deep/page.html /sdcard/Download/Skip/page.html /sdcard/Download/SkipExtra/GrantedChild/page.html /sdcard/Documents/CI-Pages/page.html'
adb shell 'rmdir /sdcard/Download/Skip/Deep /sdcard/Download/Skip /sdcard/Download/SkipExtra/GrantedChild /sdcard/Download/SkipExtra /sdcard/Documents/CI-Pages'
adb shell rm -f "$fixture_path"
printf '<!doctype html><html><head><meta charset="UTF-8"><title>增量新网页</title></head><body>保留中文</body></html>\n' > "$tmp/increment.html"
adb push "$tmp/increment.html" /sdcard/Download/ci-increment.html
tap '刷新当前目录'
folder Downloads 0 1 '增量新网页' "!$fixture_title" '!Decoy page' '!ci-not-a-webpage.log' '!SkipExtra'
capture incremental-light
cp "$window" "$report/incremental.xml"
launch allow incremental-relaunch
folder Downloads 0 1 '增量新网页' "!$fixture_title" '!SkipExtra'
echo 'PASS incremental replace, removal of a granted directory and cold relaunch' | tee -a "$report/checks.txt"

adb shell rm -f /sdcard/Download/ci-increment.html "$decoy_path"
[[ -z "$(adb shell 'find /sdcard/Download -type f -print -quit' | tr -d '\r')" ]]
tap '刷新当前目录'
folder Downloads 0 0 '还没有发现离线网页'
capture empty-light
cp "$window" "$report/empty.xml"
echo 'PASS explicit empty-directory refresh clears old entries' | tee -a "$report/checks.txt"

# Populate enough ordinary decoys to expose the normal transitional UI on video.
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
folder Downloads 0 0 '还没有发现离线网页'
cp "$report/window.xml" "$report/progress-start.xml"
adb shell rm -f /sdcard/mhtml-progress.mp4
adb shell screenrecord --size 540x960 --bit-rate 8000000 --time-limit 38 /sdcard/mhtml-progress.mp4 > "$report/screenrecord.log" 2>&1 &
recording=$!
sleep 1
tap '刷新当前目录'
wait "$recording"
adb pull /sdcard/mhtml-progress.mp4 "$report/progress-scan.mp4"
visual_ok=false
if python3 .github/scripts/assert-scan-progress-frame.py "$report/progress-scan.mp4" "$report/progress-start.xml" "$report"; then
  visual_ok=true
  echo 'PASS observed an unfilled straight discovery track and an intermediate wave with a straight remainder' | tee -a "$report/checks.txt"
else
  echo 'FAIL could not prove both scan progress shapes from the device recording' | tee -a "$report/checks.txt"
fi
folder Downloads 0 0 '已检查 3200 个文件'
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
expect Downloads '刷新当前目录' '!取消扫描'
tap '刷新当前目录'
folder Downloads 0 1 "$fixture_title"
cp "$report/window.xml" "$report/night-reduced-motion-library.xml"
adb exec-out screencap -p > "$report/night-reduced-motion-library.png"
tap "$fixture_title"
expect '阅读设置'
adb exec-out screencap -p > "$report/night-reduced-motion-reader.png"
adb shell pidof "$package" | grep -Eq '[0-9]+'
adb logcat -d -b crash > "$report/crash.log"
if grep -Fq "Process: $package," "$report/crash.log"; then
  echo 'The optimized APK crashed during smoke testing' >&2
  exit 1
fi
echo 'PASS dark + reduced-motion scan and reader entry' | tee -a "$report/checks.txt"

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
