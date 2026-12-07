#!/usr/bin/env bash
# Emulator check for Dash Cam Life. Needs a running emulator with a camera (-camera-back emulated)
# and a debug APK. The debug build lets the check use 3-second files, so the whole run takes minutes.
#
#   ./scripts/emulator-test.sh [path/to/app-debug.apk] [output folder]
#
# Prints PASS or FAIL for each check, saves screenshots and sample videos to the output folder,
# exits 1 if anything failed. Silent: every volume at 0 and do-not-disturb on.
set -u
APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
OUT="${2:-emulator-test-output}"
PKG=systems.victis.dashcam
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$OUT"
FAILS=0
pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; FAILS=$((FAILS + 1)); }
sh() { adb shell "$@" | tr -d '\r'; }
shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null || true; }
ui() {
  sleep "${1:-2}"
  adb shell rm -f /sdcard/ui.xml >/dev/null 2>&1
  for _ in 1 2 3; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && break
    sleep 1
  done
  adb shell cat /sdcard/ui.xml 2>/dev/null | tr -d '\r'
}
seen() { echo "      on screen: $(grep -o 'text="[^"]*"' <<<"$1" | grep -v 'text=""' | cut -d'"' -f2 | head -40 | paste -sd'|')"; }
# Taps the centre of the first view whose text starts with $1 (plain text, not a pattern).
tap_text() {
  local b
  b=$(ui 1 | python3 "$HERE/uifind.py" "$1" ${2:-})
  [ -z "$b" ] && return 1
  adb shell input tap $b; return 0
}
buffer() { sh run-as $PKG ls files/buffer 2>/dev/null | grep '\.mp4$' | sort -n; }
saved() { sh run-as $PKG ls files/saved 2>/dev/null | grep -v '^$'; }
running() { sh dumpsys activity services $PKG | grep -q "DashcamService"; }
note() { sh dumpsys notification --noredact | grep -q "pkg=$PKG.*id=1 "; }
pull() { adb exec-out run-as $PKG cat "$1" > "$2"; }
mp4() { python3 "$HERE/mp4check.py" "$1"; }

adb wait-for-device
SDK=$(sh getprop ro.build.version.sdk)
echo "Device Android SDK $SDK"
# Silent: no sound from the emulator at all.
for s in 0 1 2 3 4 5; do sh media volume --stream $s --set 0 >/dev/null 2>&1 || true; done
sh cmd notification set_dnd on >/dev/null 2>&1 || true
sh settings put system screen_off_timeout 1800000 >/dev/null 2>&1 || true
sh input keyevent KEYCODE_WAKEUP; sh wm dismiss-keyguard >/dev/null 2>&1 || true
adb logcat -c

# 1. Install
if adb install -r -g "$APK" >/dev/null; then pass "1 installs"; else fail "1 installs"; echo "Can't go on without the app."; exit 1; fi

# 2. Only the permissions we expect: no microphone, no location. Internet and network state are optional and only
# for Report a bug. Derek, 2026-12-07: "add the internet permission and say internet permission is optional for all these apps. It only is ever needed for you to send us a bug report".
PERMS=$(sh dumpsys package $PKG | sed -n '/requested permissions:/,/install permissions:/p')
EXTRA=$(grep -o 'android.permission.[A-Z_]*' <<<"$PERMS" | sort -u | grep -v -x -E 'android.permission.(CAMERA|FOREGROUND_SERVICE|FOREGROUND_SERVICE_CAMERA|POST_NOTIFICATIONS|WAKE_LOCK|WRITE_EXTERNAL_STORAGE|INTERNET|ACCESS_NETWORK_STATE)' || true)
if [ -z "$EXTRA" ]; then pass "2 asks only for camera, notification and background recording"; else fail "2 unexpected permissions: $EXTRA"; fi

# 3. First start: not recording, Start button shown
sh am start -W -n $PKG/.MainActivity --ez debug_clear true >/dev/null
X=$(ui 3)
if grep -q 'text="Start recording"' <<<"$X" && grep -q 'text="Not recording"' <<<"$X"; then pass "3 opens, not recording"; else fail "3 opens, not recording"; seen "$X"; fi
shot 01-start

# 4. Start recording with 3-second files, buffer of 4 files, Save keeps 6 s before and 3 s after
sh am start -n $PKG/.MainActivity --ei debug_seg_sec 3 --ei debug_buffer_segments 4 --ei debug_before_sec 6 --ei debug_after_sec 3 >/dev/null
sleep 1
if tap_text "Start recording"; then :; else fail "4 Start button not found"; fi
STARTED=$(sh date +%s)
X=$(ui 6)
if grep -q 'text="Recording"' <<<"$X" && running && note; then pass "4 records, with its notification"; else fail "4 records, with its notification"; seen "$X"; fi
shot 02-recording

# 5. Files appear and each finished one plays
sleep 8
B=$(buffer)
FIRST=$(head -1 <<<"$B")
if [ "$(wc -l <<<"$B")" -ge 2 ] && [ -n "$FIRST" ]; then
  pull "files/buffer/$FIRST" "$OUT/buffer-sample.mp4"
  R=$(mp4 "$OUT/buffer-sample.mp4")
  if [[ $R == ok* ]]; then pass "5 buffer files are playable MP4s ($R)"; else fail "5 buffer file broken: $R"; fi
else fail "5 no buffer files: $B"; fi

# 6. Rolling: after 30 s the buffer still holds at most 4 finished files + the one being written
sleep 22
B=$(buffer); N=$(wc -l <<<"$B")
OLDEST=$(( $(head -1 <<<"$B" | cut -d. -f1) / 1000 ))
if [ "$N" -le 5 ] && [ "$N" -ge 3 ] && [ "$OLDEST" -gt $((STARTED + 10)) ]; then pass "6 rolls: keeps $N files, oldest from $((OLDEST - STARTED)) s in"; else fail "6 rolling buffer: $N files, oldest $((OLDEST - STARTED)) s in"; fi

# 7. Save clip: keeps 6 s before and 3 s after, joined into one clip.mp4
tap_text "Save clip" || fail "7 Save button not found"
sleep 12
S=$(saved)
if [ "$(wc -l <<<"$S" | tr -d ' ')" = 1 ] && [ -n "$S" ]; then
  if sh run-as $PKG ls "files/saved/$S" | grep -q '^clip.mp4$'; then
    pull "files/saved/$S/clip.mp4" "$OUT/saved-clip.mp4"
    R=$(mp4 "$OUT/saved-clip.mp4"); SECS=$(awk '{print int($2)}' <<<"$R")
    if [[ $R == ok* ]] && [ "$SECS" -ge 7 ]; then pass "7 Save clip keeps one ${SECS} s video ($R)"; else fail "7 saved clip: $R"; fi
  else fail "7 saved folder has no clip.mp4: $(sh run-as $PKG ls "files/saved/$S" | paste -sd' ')"; fi
else fail "7 saved folders: $S"; fi
shot 03-saved

# 8. A hard bump saves a clip by itself
adb emu sensor set acceleration 0:45:0 >/dev/null
sleep 1
adb emu sensor set acceleration 0:9.8:0 >/dev/null
sleep 12
S=$(saved); N=$(grep -c . <<<"$S")
BUMP=$(for d in $S; do sh run-as $PKG cat "files/saved/$d/info.txt"; done | grep -c 'reason=Bump')
if [ "$N" = 2 ] && [ "$BUMP" = 1 ]; then pass "8 a hard bump saves a clip"; else fail "8 bump: $N saved, $BUMP bump"; fi

# 9. Keeps recording with the screen off
BEFORE=$(buffer | tail -1)
sh input keyevent KEYCODE_SLEEP
sleep 10
AFTER=$(buffer | tail -1)
sh input keyevent KEYCODE_WAKEUP; sh wm dismiss-keyguard >/dev/null 2>&1 || true
if [ -n "$AFTER" ] && [ "$AFTER" != "$BEFORE" ] && running; then pass "9 keeps recording with the screen off"; else fail "9 screen off: $BEFORE -> $AFTER"; fi

# 10. Leaving the app: still recording
sh input keyevent KEYCODE_HOME
sleep 7
AFTER2=$(buffer | tail -1)
if [ "$AFTER2" != "$AFTER" ] && running; then pass "10 keeps recording in the background"; else fail "10 background: $AFTER -> $AFTER2"; fi

# 11. Stop: service ends, notification goes, the last file plays
sh am start -W -n $PKG/.MainActivity >/dev/null
sleep 2
tap_text "Stop recording" || fail "11 Stop button not found"
sleep 5
LAST=$(buffer | tail -1)
pull "files/buffer/$LAST" "$OUT/last.mp4"
R=$(mp4 "$OUT/last.mp4")
X=$(ui 1)
if ! running && ! note && [[ $R == ok* ]] && grep -q 'text="Start recording"' <<<"$X"; then pass "11 stops cleanly, last file plays ($R)"; else fail "11 stop: last=$R"; seen "$X"; fi
shot 04-stopped

# 12. Saved clips screen lists both, and plays one
tap_text "Saved clips" || fail "12 Saved clips button not found"
X=$(ui 3)
if grep -q 'Bump detected' <<<"$X" && grep -q 'Saved by you' <<<"$X"; then pass "12 saved clips list both"; else fail "12 clips list"; seen "$X"; fi
shot 05-clips
tap_text "Saved by you" --contains || fail "12b clip row not found"
X=$(ui 4)
if grep -q 'Copy to phone gallery' <<<"$X"; then pass "12b clip opens in the player"; else fail "12b player"; seen "$X"; fi
shot 06-player

# 13. Copy to the phone's gallery
tap_text "Copy to phone gallery" || fail "13 Copy button not found"
sleep 4
G=$(sh content query --uri content://media/external/video/media --projection _display_name 2>/dev/null | grep -c 'DashCamLife_')
if [ "$G" -ge 1 ]; then pass "13 copies the clip to the gallery"; else fail "13 gallery copy"; seen "$(ui 1)"; fi

# 14. Delete asks first, then deletes
tap_text "Delete" || fail "14 Delete button not found"
X=$(ui 2)
if grep -q "can't be brought back\|can&apos;t be brought back" <<<"$X"; then
  tap_text "DELETE" || tap_text "Delete" || true
  sleep 2
  N=$(saved | grep -c .)
  if [ "$N" = 1 ]; then pass "14 delete asks first, then deletes"; else fail "14 delete: $N left"; fi
else fail "14 delete didn't ask"; seen "$X"; fi

# 15. Settings screen
sh am start -W -n $PKG/.MainActivity >/dev/null
tap_text "Settings" || fail "15 Settings button not found"
X=$(ui 2)
if grep -q 'Video quality' <<<"$X" && grep -q 'Hard bumps' <<<"$X"; then pass "15 settings screen"; else fail "15 settings"; seen "$X"; fi
shot 07-settings
tap_text "1080p" && X=$(ui 1)
if grep -q 'text="720p' <<<"$X"; then pass "15b quality changes"; else fail "15b quality change"; fi
tap_text "720p" >/dev/null || true

# 16. No crash anywhere in the run
if adb logcat -d | grep -A3 'FATAL EXCEPTION' | grep -q "$PKG"; then fail "16 the app crashed"; adb logcat -d | grep -A15 'FATAL EXCEPTION' | head -40; else pass "16 no crashes"; fi
adb logcat -d -s Dashcam:* | tail -20

echo
if [ "$FAILS" = 0 ]; then echo "All checks passed."; else echo "$FAILS check(s) failed."; fi
[ "$FAILS" = 0 ]
