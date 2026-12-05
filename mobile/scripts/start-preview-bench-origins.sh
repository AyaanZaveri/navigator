#!/usr/bin/env bash
set -euo pipefail
# Called only on disposable CI runners by mobile-preview-latency.yml.
# Starts two throttled media origins and the benchmark row collector.
fixture=${1:?Specify the fixture folder}
temp=${2:?Specify a folder for logs and rows}
here=$(cd "$(dirname "$0")" && pwd)
server="$here/../../scripts/aether-fixture-server.py"
# Debrid-like: slow connection setup and first byte, 100 Mbit/s per
# connection, 300 Mbit/s shared by every connection.
FIXTURE_CONNECT_MS=250 FIXTURE_LATENCY_MS=200 FIXTURE_BYTES_PER_SECOND=12500000 FIXTURE_TOTAL_BYTES_PER_SECOND=37500000 \
  nohup python3 "$server" "$fixture" 18770 > "$temp/origin-debrid.log" 2>&1 &
# Slow link, from a user's trace of a 4K remux on TorBox: about 130 ms to
# first byte, 40 Mbit/s per connection, and 64 Mbit/s in total.
FIXTURE_CONNECT_MS=150 FIXTURE_LATENCY_MS=120 FIXTURE_BYTES_PER_SECOND=5000000 FIXTURE_TOTAL_BYTES_PER_SECOND=8000000 \
  nohup python3 "$server" "$fixture" 18771 > "$temp/origin-slow.log" 2>&1 &
nohup python3 "$here/preview-bench-collector.py" "$temp/preview-bench.jsonl" 18790 > "$temp/collector.log" 2>&1 &
ls -l "$fixture"
curl --fail --silent --show-error --retry 8 --retry-connrefused --head http://127.0.0.1:18770/hevc-2160p.mkv
curl --fail --silent --show-error --retry 8 --retry-connrefused --head http://127.0.0.1:18771/hevc-1080p.mkv
curl --fail --silent --show-error --retry 8 --retry-connrefused -X POST -H 'Content-Type: application/json' \
  -d '{"scenario":"collector-check","label":"ci"}' http://127.0.0.1:18790/row
