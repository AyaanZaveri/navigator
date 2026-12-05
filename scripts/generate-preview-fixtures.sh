#!/usr/bin/env bash
set -euo pipefail
# Generates the seek preview test titles into the given folder. Both have
# 5-second keyframes, and film-grain noise keeps keyframes large, as in a
# UHD remux. Encoding the 4K title takes about 40 minutes on a GitHub-hosted
# runner, so CI keeps the result in the Actions cache (see
# .github/workflows/ci-media-fixtures.yml).
output=${1:?Specify an output folder}
mkdir -p "$output"
# A 4K HEVC 10-bit remux-like title.
ffmpeg -v error -y -f lavfi -i 'testsrc2=size=3840x2160:rate=24:duration=330' -f lavfi -i 'sine=frequency=440:duration=330' \
  -vf 'noise=alls=8:allf=t,format=yuv420p10le' -c:v libx265 -preset ultrafast -b:v 40M -maxrate 60M -bufsize 80M \
  -x265-params 'log-level=error:keyint=120:min-keyint=120:scenecut=0' -c:a aac "$output/hevc-2160p.mkv"
# A 1080p HEVC 8-bit title, for devices without a 10-bit HEVC decoder.
ffmpeg -v error -y -f lavfi -i 'testsrc2=size=1920x1080:rate=24:duration=330' -f lavfi -i 'sine=frequency=440:duration=330' \
  -vf 'noise=alls=8:allf=t,format=yuv420p' -c:v libx265 -preset ultrafast -b:v 8M \
  -x265-params 'log-level=error:keyint=120:min-keyint=120:scenecut=0' -c:a aac "$output/hevc-1080p.mkv"
ls -l "$output"
