#!/usr/bin/env bash
set -euo pipefail
# Called only on disposable CI runners by mobile-preview-latency.yml.
platform=${1:?Specify android or ios}
rows=${2:?Specify the collector rows file}
output=${3:?Specify an output folder}
device=${4:-}
here=$(cd "$(dirname "$0")" && pwd)
result=0
measure() {
  local label=$1 port=$2 file=$3
  echo "::group::$label"
  if ! python3 "$here/run-preview-bench.py" "$platform" "$rows" "$output/$label" \
    "http://127.0.0.1:$port/$file" http://127.0.0.1:18790 "$label" ${device:+--device "$device"}; then
    result=1
  fi
  echo "::endgroup::"
}
measure 2160p-debrid 18770 hevc-2160p.mkv
measure 2160p-slow 18771 hevc-2160p.mkv
measure 1080p-debrid 18770 hevc-1080p.mkv
exit "$result"
