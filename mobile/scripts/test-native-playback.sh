#!/usr/bin/env bash
set -euo pipefail
# Called only for the disposable CI emulator/simulator by mobile-playback.yml.
platform=${1:?Specify android or ios}
device=${2:?Specify the installed app device}
case "$platform" in android|ios) ;; *) exit 2 ;; esac
engine=${3:-expo}
case "$platform:$engine" in android:expo|ios:expo|ios:aether) ;; *) exit 2 ;; esac
folder="${NAVIGATOR_PLAYBACK_RESULTS:-test-results/playback}"
mkdir -p "$folder"
result=0
open_ios_lab() {
  local destination=$1 attempt ready
  for attempt in 1 2 3; do
    ready="$destination/readiness-$attempt"
    mkdir -p "$ready"
    xcrun simctl terminate "$device" app.navigator.mobile 2>/dev/null || true
    # A retry can foreground the app before sending the deep link if
    # SpringBoard did not launch it on the first attempt.
    if [ "$attempt" != 1 ]; then
      xcrun simctl launch "$device" app.navigator.mobile >> "$ready/launch.log" 2>&1 || true
    fi
    if xcrun simctl openurl "$device" 'navigator-mobile:///playback-lab' 2>&1 | tee -a "$ready/launch.log" &&
      maestro test --device "$device" -e TARGET_ID=playback-lab --format junit --output "$ready/report.xml" \
        --test-output-dir "$ready" --debug-output "$ready" tests/capture-ready.yaml | tee "$ready/maestro.log"; then
      return 0
    fi
    sleep 2
  done
  echo "Playback lab did not open after three attempts: $destination" >&2
  return 1
}
run_case() {
  local fixture=$1 flow=$2
  local destination="$folder/$fixture"
  if [[ "$flow" = catalog-* ]]; then destination="$folder/catalog-$fixture"; fi
  mkdir -p "$destination"
  echo "Testing $fixture: $flow"
  if [ "$platform" = ios ]; then
    # A cold deep link bypasses the floating tab bar and does not erase the
    # simulator's system permissions between cases.
    if ! open_ios_lab "$destination"; then
      result=1
      return
    fi
  fi
  if ! maestro test --device "$device" -e FIXTURE="$fixture" -e ENGINE="$engine" -e PLATFORM="$platform" \
    --format junit --output "$destination/report.xml" \
    --test-output-dir "$destination" --debug-output "$destination" \
    "tests/playback/$flow.yaml" | tee "$destination/maestro.log"; then
    result=1
    return
  fi
  local evidence
  case "$flow" in
    supported) evidence='preview-displayed.png' ;;
    cache) evidence='preview-cache-comparison.png' ;;
    chapters) evidence='chapter-images-displayed.png' ;;
    subtitles) evidence='subtitle-rendered.png' ;;
    catalog-supported) evidence='catalog-rendered.png' ;;
    catalog-probe)
      if [ -n "$(find "$destination" -name 'catalog-rejected.png' -print -quit)" ]; then
        evidence='catalog-rejected.png'
      else
        evidence='catalog-rendered.png'
      fi
      ;;
    adaptive) evidence='adaptive-rendered.png' ;;
    adaptive-probe)
      if [ -n "$(find "$destination" -name 'adaptive-rejected.png' -print -quit)" ]; then
        evidence='adaptive-rejected.png'
      else
        evidence='adaptive-rendered.png'
      fi
      ;;
    unsupported) evidence='unsupported-source.png' ;;
    probe)
      # A probe must take precisely one branch and leave corresponding evidence.
      if [ -n "$(find "$destination" -name 'codec-rejected.png' -print -quit)" ]; then
        evidence='codec-rejected.png'
      else
        evidence='preview-displayed.png'
      fi
      ;;
  esac
  if [ -z "$(find "$destination" -name "$evidence" -print -quit)" ]; then
    echo "Missing playback evidence: $destination/$evidence" >&2
    result=1
  fi
  if [ "$flow" = subtitles ] && [ -z "$(find "$destination" -name 'subtitle-disabled.png' -print -quit)" ]; then
    echo "Missing subtitle-disable evidence: $destination" >&2
    result=1
  fi
  if [ "$fixture:$flow" = mkv-av1-subs:catalog-supported ] && [ -z "$(find "$destination" -name 'catalog-subtitle-rendered.png' -print -quit)" ]; then
    echo "Missing catalog subtitle evidence: $destination" >&2
    result=1
  fi
  if [ "$engine" = aether ] && [[ "$flow" = cache || "$flow" = chapters || "$flow" = supported || "$flow" = subtitles || ( "$flow" = probe && "$evidence" = preview-displayed.png ) ]]; then
    if [ -z "$(find "$destination" -name 'audio-track-selected.png' -print -quit)" ]; then
      echo "Missing audio track selection evidence: $destination" >&2
      result=1
    fi
  fi
}

run_android_catalog_scrub() {
  local fixture=$1
  local destination="$folder/catalog-$fixture"
  mkdir -p "$destination"
  echo "Testing $fixture: catalog scrub thumbnail (android)"
  if ! maestro test --device "$device" -e FIXTURE="$fixture" -e ENGINE="$engine" -e PLATFORM="$platform" \
    --format junit --output "$destination/open-report.xml" \
    --test-output-dir "$destination" --debug-output "$destination" \
    "tests/playback/catalog-scrub-open.yaml" | tee "$destination/maestro-open.log"; then
    result=1
    return
  fi

  local coords='' action='' x1 x2 y
  for attempt in 1 2 3 4 5; do
    if timeout 15 adb -s "$device" shell uiautomator dump /sdcard/navigator-timeline.xml >/dev/null 2>&1 \
      && timeout 15 adb -s "$device" shell cat /sdcard/navigator-timeline.xml > "$destination/timeline-hierarchy.xml" 2>/dev/null \
      && coords=$(python3 scripts/catalog-timeline-action.py "$destination/timeline-hierarchy.xml"); then
      read -r action x1 x2 y <<< "$coords"
      if [ "$action" = scrub ]; then break; fi
      if [ "$action" = dismiss ]; then
        cp "$destination/timeline-hierarchy.xml" "$destination/immersive-onboarding.xml"
        adb -s "$device" shell input tap "$x1" "$x2"
      fi
    fi
    action=''
    sleep 1
  done

  if [ "$action" != scrub ]; then
    echo "Could not locate catalog-player-timeline bounds for $fixture" >&2
    timeout 15 adb -s "$device" exec-out screencap -p > "$destination/timeline-missing.png" || true
    result=1
    return
  fi

  echo "Scrubbing $fixture timeline from ($x1,$y) to ($x2,$y)"
  adb -s "$device" shell input swipe "$x1" "$y" "$x2" "$y" 5000 &
  local swipe_pid=$!
  sleep 1.8
  timeout 15 adb -s "$device" exec-out screencap -p > "$destination/catalog-scrub-thumbnail.png" || true
  sleep 1.8
  timeout 15 adb -s "$device" exec-out screencap -p > "$destination/catalog-scrub-thumbnail-2.png" || true
  wait "$swipe_pid" || true
  sleep 0.8
  timeout 15 adb -s "$device" exec-out screencap -p > "$destination/catalog-after-scrub.png" || true

  if ! maestro test --device "$device" -e FIXTURE="$fixture" -e ENGINE="$engine" -e PLATFORM="$platform" \
    --format junit --output "$destination/report.xml" \
    --test-output-dir "$destination" --debug-output "$destination" \
    "tests/playback/catalog-scrub-verify.yaml" | tee "$destination/maestro.log"; then
    result=1
    return
  fi

  if [ ! -s "$destination/catalog-scrub-thumbnail.png" ]; then
    echo "Missing scrub thumbnail screenshot: $destination/catalog-scrub-thumbnail.png" >&2
    result=1
  fi
}

# Required baseline uses real frames and thumbnails, not fixture screenshots.
run_case mp4-avc cache
run_case mp4-chapters chapters
if [ "$platform" = android ] || [ "$engine" = aether ]; then
  run_case mkv-avc supported
  run_case webm-vp9 supported
else
  # AVPlayer baseline does not promise these containers. Record what this
  # simulator can render or explicitly rejects, rather than assume support.
  run_case mkv-avc probe
  run_case webm-vp9 probe
fi
if [ "$engine" = aether ]; then
  run_case mkv-av1-subs subtitles
else
  run_case mkv-av1-subs probe
fi
# HEVC decoder availability is device/OS dependent. Require a native frame and
# preview, or an explicit unsupported error, and preserve which was observed.
run_case mp4-hevc probe
if [ "$engine" = aether ]; then
  # Exercise the actual catalog player, not only the lab adapter, with each
  # bundled source and the same native engine routing as normal streams.
  for fixture in mp4-avc mkv-avc webm-vp9 mkv-av1-subs mp4-chapters; do
    run_case "$fixture" catalog-supported
  done
  run_case mp4-hevc catalog-probe
elif [ "$platform" = android ]; then
  for fixture in mp4-avc mkv-avc; do
    run_android_catalog_scrub "$fixture"
  done
fi
if [ "${NAVIGATOR_ADAPTIVE_FIXTURES:-0}" = 1 ]; then
  if [ "$platform" = android ]; then
    adb -s "$device" reverse tcp:8765 tcp:8765
    adb -s "$device" reverse tcp:8766 tcp:8766
  fi
  python3 scripts/prepare-adaptive-playback-fixtures.py --serve 8765 --directory "${RUNNER_TEMP:?}/navigator-adaptive-fixtures" \
    > "$folder/adaptive-origin.log" 2>&1 &
  origin_pid=$!
  range_origin_pid=''
  trap 'kill "$origin_pid" 2>/dev/null || true; if [ -n "$range_origin_pid" ]; then kill "$range_origin_pid" 2>/dev/null || true; fi' EXIT
  for attempt in {1..15}; do
    if curl -fsS -o /dev/null http://127.0.0.1:8765/hls/playlist.m3u8; then break; fi
    if ! kill -0 "$origin_pid" 2>/dev/null; then break; fi
    sleep 1
  done
  curl -fsS -o /dev/null http://127.0.0.1:8765/dash/manifest.mpd
  run_case adaptive-hls adaptive
  if [ "$platform" = android ]; then run_case adaptive-dash adaptive; else run_case adaptive-dash adaptive-probe; fi
  if [ "$engine" = aether ] || [ "$platform" = android ]; then
    # Reuse the existing byte-range test server for a remote catalog MKV.
    range_dir="${RUNNER_TEMP:?}/navigator-remote-fixture"
    mkdir -p "$range_dir"
    cp assets/playback/mkv-avc.mkv "$range_dir/fixture.mkv"
    python3 ../scripts/aether-fixture-server.py "$range_dir" 8766 > "$folder/range-origin.log" 2>&1 &
    range_origin_pid=$!
    for attempt in {1..15}; do
      if curl -fsS -o /dev/null http://127.0.0.1:8766/fixture.mkv; then break; fi
      if ! kill -0 "$range_origin_pid" 2>/dev/null; then break; fi
      sleep 1
    done
    test "$(curl -fsS -o /dev/null -w '%{http_code}' -H 'Range: bytes=0-31' http://127.0.0.1:8766/fixture.mkv)" = 206
    if [ "$engine" = aether ]; then
      run_case remote-mkv-avc catalog-supported
    else
      run_android_catalog_scrub remote-mkv-avc
      run_android_catalog_scrub adaptive-hls
    fi
  fi
fi
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "### $platform native media results ($engine)"
    echo
    echo '| Fixture | Required outcome | Observed |'
    echo '|---|---|---|'
    for dest in "$folder"/*/; do
      name=$(basename "$dest")
      dest="$folder/$name"
      expected='Playback and preview'
      if [ "$name" = catalog-mp4-hevc ]; then
        expected='Catalog compatibility probe (HEVC)'
      elif [ "$name" = catalog-mkv-av1-subs ]; then
        expected='Catalog playback and display embedded subtitles'
      elif [[ "$name" = catalog-* ]] && [ "$platform" = android ]; then
        expected='Catalog playback, scrub drag, and live thumbnail display (Media3 ExoPlayer)'
      elif [[ "$name" = catalog-* ]]; then
        expected='Catalog playback and advancing clock (AetherEngine)'
      elif [ "$name" = mp4-avc ]; then
        expected='Playback and uncached/cached previews'
      elif [ "$name" = mp4-chapters ]; then
        expected='Playback, preview and chapter images'
      elif [ "$name" = mkv-av1-subs ] && [ "$engine" = aether ]; then
        expected='Playback, preview and display/disable embedded subtitles'
      elif [ "$name" = adaptive-hls ] || { [ "$name" = adaptive-dash ] && [ "$platform" = android ]; }; then
        expected='Playback and seek'
      elif [ "$name" = adaptive-dash ]; then
        expected='Compatibility probe'
      elif [[ "$name" = mp4-hevc || "$name" = mkv-av1-subs ]]; then
        expected='Compatibility probe'
      elif [ "$platform:$engine" = ios:expo ] && [[ "$name" = mkv-avc || "$name" = webm-vp9 ]]; then
        expected='Compatibility probe (AVPlayer usually rejects)'
      fi
      observed='FAILED or incomplete; see logs'
      # The screenshots only exist if their preceding native-event assertions
      # passed. The final report must also show no failed or errored tests.
      if [ -f "$dest/report.xml" ] && python3 - "$dest/report.xml" <<'PY'
import sys
from xml.etree import ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
cases = list(root.iter("testcase"))
sys.exit(0 if cases and not any(case.find("failure") is not None or case.find("error") is not None or case.find("skipped") is not None for case in cases) else 1)
PY
      then
        if [ -n "$(find "$dest" \( -name 'codec-rejected.png' -o -name 'adaptive-rejected.png' -o -name 'catalog-rejected.png' \) -print -quit)" ]; then
          observed='Rejected (not playable)'
        elif [ -n "$(find "$dest" -name 'unsupported-source.png' -print -quit)" ]; then
          observed='Expected rejection (not playable)'
        elif [ -n "$(find "$dest" -name 'adaptive-rendered.png' -print -quit)" ]; then
          observed='Rendered and sought in adaptive media'
        elif [ -n "$(find "$dest" -name 'preview-cache-comparison.png' -print -quit)" ]; then
          observed='Rendered and displayed uncached/cached previews'
        elif [ -n "$(find "$dest" -name 'subtitle-rendered.png' -print -quit)" ] && [ -n "$(find "$dest" -name 'subtitle-disabled.png' -print -quit)" ]; then
          observed='Rendered, extracted preview, displayed and disabled embedded subtitles'
        elif [ -n "$(find "$dest" -name 'catalog-scrub-thumbnail.png' -print -quit)" ]; then
          observed='Catalog playback rendered, scrubbed, and displayed live thumbnail'
        elif [ -n "$(find "$dest" -name 'catalog-subtitle-rendered.png' -print -quit)" ]; then
          observed='Catalog playback rendered, clock advanced and subtitles displayed'
        elif [ -n "$(find "$dest" -name 'catalog-rendered.png' -print -quit)" ]; then
          observed='Catalog playback rendered and clock advanced'
        elif [ -n "$(find "$dest" -name 'preview-displayed.png' -print -quit)" ]; then
          observed='Rendered and extracted preview'
          if [ "$name" = mp4-chapters ]; then observed='Rendered and extracted chapter images'; fi
        fi
      fi
      echo "| $name | $expected | $observed |"
    done
    echo
    if [ "$engine" = aether ]; then
      echo 'Supported local lab clips require native audio track discovery and selection. The AV1 clip also requires the exact embedded subtitle cue in the lab and catalog player.'
      echo
    fi
    echo 'Preview timings are request-to-display samples on this runner. Simulator evidence does not establish audio output quality, HDR, hardware decoding, or device-wide codec support.'
  } >> "$GITHUB_STEP_SUMMARY"
fi
exit "$result"
