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

# A slow software-rendered emulator can raise "isn't responding" dialogs for
# system apps such as the launcher. They cover the app and take the flows'
# key presses, so hide them and close any that are already open.
adb shell settings put global hide_error_dialogs 1 || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null || true

adb install -r "$apk"
# turns on ArtTrace before the app starts; builds without it ignore the tag.
adb shell setprop log.tag.NavigatorArt DEBUG
adb logcat -c

status=0
measure() {
  local name="$1" setup="$2" flow="$3"
  echo "::group::$label $name"
  if ! maestro test --format junit --output "$out/$name-setup.xml" "$here/$setup"; then
    echo "::warning::$label: $name setup failed"
    adb exec-out screencap -p > "$out/$name-setup-failed.png" || true
    status=1
    echo "::endgroup::"
    return
  fi
  adb shell dumpsys gfxinfo "$pkg" reset > /dev/null
  if ! maestro test --format junit --output "$out/$name.xml" "$here/$flow"; then
    echo "::warning::$label: $name flow failed"
    status=1
  fi
  adb shell dumpsys gfxinfo "$pkg" > "$out/$name-gfxinfo.txt"
  adb exec-out screencap -p > "$out/$name.png" || true
  echo "::endgroup::"
}

measure home home-setup.yaml home-scroll.yaml
measure episodes episodes-setup.yaml episodes-swipe.yaml
measure library library-setup.yaml library-scroll.yaml

adb logcat -d -s NavigatorArt:D > "$out/art-trace.txt" || true
adb logcat -d > "$out/logcat.txt" || true
python3 "$here/summary.py" "$out" > "$out/summary.json"
cat "$out/summary.json"
exit $status
