#!/usr/bin/env bash
# Boots a headless Pixel 7 emulator (API 34, x86_64, software GPU) and
# waits until Android has finished booting. Uses only the runner's SDK, as
# the repository allows no third-party actions.
set -euo pipefail

tools="$ANDROID_HOME/cmdline-tools/latest/bin"
image="system-images;android-34;google_apis;x86_64"
yes | "$tools/sdkmanager" --licenses > /dev/null || true
"$tools/sdkmanager" --install emulator platform-tools "$image" > /dev/null
# avdmanager and the emulator look in different default folders on the runner.
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$tools/avdmanager" create avd --force --name fps --package "$image" --device pixel_7
"$ANDROID_HOME/emulator/emulator" -list-avds

ls -l /dev/kvm || true
"$ANDROID_HOME/emulator/emulator" -accel-check || true
# swiftshader_indirect crashed without a message once Home drew its blurs,
# so the default is ANGLE on SwiftShader. FPS_GPU picks another mode.
gpu="${FPS_GPU:-swangle_indirect}"
echo "GPU mode: $gpu"
# the subshell writes the emulator's exit code, so a crash shows its signal
# (139 is a segmentation fault).
(
  "$ANDROID_HOME/emulator/emulator" -avd fps -no-window -gpu "$gpu" -no-snapshot -noaudio \
    -no-boot-anim -no-metrics -cores 4 -memory 4096 -accel on
  echo "The emulator exited with code $?."
) > emulator.log 2>&1 &
pid=$!

adb="$ANDROID_HOME/platform-tools/adb"
"$adb" start-server
# wait-for-device has no timeout, and waits forever for an emulator that crashed.
for _ in $(seq 1 240); do
  if ! kill -0 "$pid" 2>/dev/null; then
    echo "The emulator exited."
    cat emulator.log
    exit 1
  fi
  if [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
    "$adb" shell input keyevent 82 || true
    echo "Emulator booted."
    exit 0
  fi
  sleep 3
done
echo "The emulator did not boot in 12 minutes."
tail -80 emulator.log
exit 1
