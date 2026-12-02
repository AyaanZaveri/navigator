#!/usr/bin/env bash
# Run against an installed APK on the disposable Android CI emulator.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo "Use the disposable CI emulator only" >&2; exit 1; }
out=test-results/predictive-back
mkdir -p "$out"
app_id=app.navigator.mobile
device_connected() { [ "$(timeout 5 adb get-state 2>/dev/null || true)" = device ]; }
# Distinguish a lost transport from a failing app assertion for the CI retry.
require_device() {
  if ! device_connected; then
    echo 'Android emulator disconnected during predictive Back verification.' >&2
    exit 75
  fi
}
require_device
timeout 10 adb shell getprop ro.build.version.sdk | tee "$out/api-level.txt"
timeout 10 adb shell settings get secure navigation_mode | tee "$out/navigation-mode.txt"
timeout 15 adb shell dumpsys package "$app_id" > "$out/package.txt"
# Launch outside Maestro so a delayed launcher ANR cannot obscure the app.
# For a development client the caller has already connected to Metro.
if [[ $# == 0 ]]; then
  timeout 20 adb shell pm clear "$app_id"
  timeout 20 adb shell am start -W -n "$app_id/.MainActivity"
fi
# Pixel Launcher can show an unrelated ANR while the app is already visible.
# Stop only the launcher on the disposable emulator, never Navigator.
timeout 15 adb shell am force-stop com.google.android.apps.nexuslauncher
timeout 10 adb logcat -c
timeout 130 adb shell screenrecord --time-limit 120 /sdcard/navigator-predictive-back.mp4 > "$out/screenrecord.log" 2>&1 &
recorder=$!
cleanup() {
  timeout 10 adb shell pkill -INT screenrecord || kill "$recorder" 2>/dev/null || true
  wait "$recorder" || true
  timeout 20 adb pull /sdcard/navigator-predictive-back.mp4 "$out/gesture.mp4" || true
  timeout 15 adb logcat -d -v brief > "$out/logcat.txt" || true
  timeout 15 adb exec-out screencap -p > "$out/final-screen.png" || true
}
trap cleanup EXIT
result=0
flow=${1:-tests/android-back-gestures.yaml}
maestro test --format junit --output "$out/report.xml" --test-output-dir "$out" --debug-output "$out" "$flow" 2>&1 | tee "$out/maestro.log" || result=$?
require_device
if ! timeout 15 adb logcat -d -v brief -s NavigatorBack:D '*:S' | tee "$out/native-back.log"; then
  require_device
  exit 1
fi
node --input-type=module - "$out/native-back.log" "$flow" <<'JS' || result=$?
import { readFileSync } from 'node:fs';
import { completedInteractiveBackCount } from './scripts/verify-predictive-back-log.mjs';
const log = readFileSync(process.argv[2], 'utf8');
const count = completedInteractiveBackCount(log);
const full = process.argv[3].endsWith('android-back-full.yaml');
const overlays = completedInteractiveBackCount(log, 'overlay');
console.log(`Completed interactive Back previews: ${count}; stream overlays: ${overlays}`);
if (count < (full ? 5 : 3) || (full && overlays < 1)) process.exitCode = 1;
JS
# Root Home should leave the task via Android's own launcher preview.
if [[ "$result" == 0 && "$flow" == *android-back-full.yaml ]]; then
  launcher=$(timeout 10 adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -1 | cut -d/ -f1)
  timeout 20 adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME
  timeout 20 adb shell am start -W -n "$app_id/.MainActivity"
  sleep 3
  timeout 15 adb logcat -d -v brief -s CoreBackPreview:D '*:S' > "$out/system-back-before.log"
  timeout 10 adb shell input swipe 6 800 460 800 800
  # Android 16's windows-only dump omits mCurrentFocus. Read the full
  # WindowManager dump and allow the launcher transition to settle, while
  # still requiring actual window focus and a new committed system preview.
  launcher_focused=0
  for _ in $(seq 1 10); do
    timeout 10 adb shell dumpsys window > "$out/root-back-window.txt" || true
    if grep -F 'mCurrentFocus' "$out/root-back-window.txt" | grep -F "$launcher/"; then
      launcher_focused=1
      break
    fi
    sleep 1
  done
  require_device
  [[ "$launcher_focused" == 1 ]] || result=1
  # Launcher focus can precede the system animation's completion callback.
  # Wait for the new committed event, not just the destination or onset.
  system_commit=0
  for _ in $(seq 1 10); do
    timeout 15 adb logcat -d -v brief -s CoreBackPreview:D '*:S' > "$out/system-back-after.log" || true
    require_device
    # Only count new system events from this final swipe, not prior route gestures.
    if python3 - "$out/system-back-before.log" "$out/system-back-after.log" <<'PY'
import pathlib, sys
before, after = [pathlib.Path(p).read_text().splitlines() for p in sys.argv[1:]]
new = after[len(before):] if after[:len(before)] == before else []
if not any('backType=1' in line and 'triggerBack=true' in line for line in new):
    sys.exit(1)
print('Verified Android system back-to-launcher preview')
PY
    then
      system_commit=1
      break
    fi
    sleep 1
  done
  [[ "$system_commit" == 1 ]] || result=1
fi
exit "$result"
