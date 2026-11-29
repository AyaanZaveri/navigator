#!/usr/bin/env bash
# Run against a standalone APK on the disposable Android CI emulator.
set -euo pipefail
out=test-results/predictive-back
mkdir -p "$out"
app_id=app.navigator.mobile
adb shell getprop ro.build.version.sdk | tee "$out/api-level.txt"
adb shell settings get secure navigation_mode | tee "$out/navigation-mode.txt"
adb shell dumpsys package "$app_id" > "$out/package.txt"
adb logcat -c
adb shell screenrecord --time-limit 120 /sdcard/navigator-predictive-back.mp4 > "$out/screenrecord.log" 2>&1 &
recorder=$!
cleanup() {
  adb shell pkill -INT screenrecord || true
  wait "$recorder" || true
  adb pull /sdcard/navigator-predictive-back.mp4 "$out/gesture.mp4" || true
  adb logcat -d -v brief > "$out/logcat.txt" || true
  adb exec-out screencap -p > "$out/final-screen.png" || true
}
trap cleanup EXIT
result=0
flow=${1:-.maestro/android-back.yaml}
maestro test --format junit --output "$out/report.xml" --test-output-dir "$out" --debug-output "$out" "$flow" || result=$?
adb logcat -d -v brief -s NavigatorBack:D '*:S' | tee "$out/native-back.log"
node --input-type=module - "$out/native-back.log" <<'JS' || result=$?
import { readFileSync } from 'node:fs';
import { completedInteractiveBackCount } from './scripts/verify-predictive-back-log.mjs';
const count = completedInteractiveBackCount(readFileSync(process.argv[2], 'utf8'));
console.log(`Completed interactive Back previews: ${count}`);
if (count < 2) process.exitCode = 1;
JS
exit "$result"
