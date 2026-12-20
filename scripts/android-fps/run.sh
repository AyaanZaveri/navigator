#!/usr/bin/env bash
# Measures Android frame pacing on a booted emulator: Home, an episode rail
# and the library grid. Each part runs a setup flow, resets the frame
# counters, runs the measured flow and saves `dumpsys gfxinfo`.
#
#   scripts/android-fps/run.sh <label> <apk> <output dir>
set -uo pipefail

label="$1"
apk="$2"
out="$3/$label"
here="$(cd "$(dirname "$0")" && pwd)"
pkg=app.navigator.android.debug
mkdir -p "$out"
# absolute, as the flows save screenshots to it.
out="$(cd "$out" && pwd)"

# A slow software-rendered emulator can raise "isn't responding" dialogs for
# system apps such as the launcher. They cover the app and take the flows'
# key presses, so hide them and close any that are already open.
adb shell settings put global hide_error_dialogs 1 || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null || true

adb install -r "$apk"
# turns on ArtTrace before the app starts; builds without it ignore the tag.
adb shell setprop log.tag.NavigatorArt DEBUG
echo "NavigatorArt log level: $(adb shell getprop log.tag.NavigatorArt | tr -d '\r')"
adb logcat -c
# Maestro's own logging fills the logcat buffer in seconds, so stream the
# trace to a file for the whole run rather than read the buffer at the end.
adb logcat -s NavigatorArt:D > "$out/art-trace.txt" 2>/dev/null &
trace=$!

# adb waits forever for a device that went away, so every call has a limit.
adbt() { timeout 60 adb "$@"; }

# Saves why the emulator went away: its own log, the runner's memory and any
# kernel out-of-memory kills.
diagnose() {
  echo "::warning::$label: the emulator is gone"
  pgrep -a qemu || echo "No emulator process is running."
  free -m || true
  sudo dmesg 2>/dev/null | grep -iE "out of memory|oom|killed process" | tail -20 || true
  if [ -f emulator.log ]; then
    cp emulator.log "$out/emulator.log"
    tail -60 emulator.log
  fi
}

status=0
lost=0
measure() {
  local name="$1" setup="$2" flow="$3"
  if [ "$lost" = 1 ]; then return; fi
  if [ "$(adbt get-state 2>/dev/null | tr -d '\r')" != "device" ]; then
    lost=1
    status=1
    diagnose
    return
  fi
  echo "::group::$label $name"
  # marks the trace, so summary.py counts each card under the flow that drew it.
  adbt shell log -p d -t NavigatorArt "part $name-setup" || true
  if ! maestro test --format junit --output "$out/$name-setup.xml" "$here/$setup"; then
    echo "::warning::$label: $name setup failed"
    adbt exec-out screencap -p > "$out/$name-setup-failed.png" || true
    status=1
    echo "::endgroup::"
    return
  fi
  adbt shell dumpsys gfxinfo "$pkg" reset > /dev/null
  adbt shell log -p d -t NavigatorArt "part $name" || true
  if ! maestro test -e OUT="$out" --format junit --output "$out/$name.xml" "$here/$flow"; then
    echo "::warning::$label: $name flow failed"
    status=1
  fi
  adbt shell dumpsys gfxinfo "$pkg" > "$out/$name-gfxinfo.txt"
  adbt exec-out screencap -p > "$out/$name.png" || true
  echo "::endgroup::"
}

measure home home-setup.yaml home-scroll.yaml
measure episodes episodes-setup.yaml episodes-swipe.yaml
measure library library-setup.yaml library-scroll.yaml

kill "$trace" 2>/dev/null || true
if [ "$lost" = 0 ]; then
  adbt logcat -d > "$out/logcat.txt" || true
fi
[ -f emulator.log ] && cp emulator.log "$out/emulator.log"
python3 "$here/summary.py" "$out" > "$out/summary.json"
cat "$out/summary.json"
exit $status
