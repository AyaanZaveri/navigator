#!/usr/bin/env python3
"""Bounded, local Foundation download lab. Starts no app or external service."""
import argparse
import hashlib
import json
import random
import re
import statistics
import subprocess
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

MIB = 1 << 20
ETAG = '"navigator-fixture-v1"'
CHUNK = 128 * 1024
RATE = 8 * MIB


class FixtureServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, payload):
        super().__init__(("127.0.0.1", 0), FixtureHandler)
        self.payload = payload
        self.lock = threading.Lock()
        self.events = []
        self.next_send = 0.0

    def reset(self):
        with self.lock:
            self.events.clear()
            self.next_send = 0.0

    def pace_shared(self, size):
        with self.lock:
            # Advance one virtual aggregate send clock. Do not add timer
            # overshoot to the rate limit (that would favor more connections).
            if self.next_send == 0:
                self.next_send = time.monotonic()
            self.next_send += size / RATE
            target = self.next_send
        time.sleep(max(0, target - time.monotonic()))


class FixtureHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def handle(self):
        try:
            super().handle()
        except (BrokenPipeError, ConnectionResetError):
            # Expected when a client pauses or cancels a transfer.
            pass

    def log_message(self, *args):
        pass

    def do_GET(self):
        mode = urlsplit(self.path).path.removeprefix("/")
        payload = self.server.payload
        total = len(payload)
        requested = self.headers.get("Range")
        validator = None if mode == "no-validator" else ETAG
        if mode == "changed":
            validator = '"navigator-fixture-v2"'
        start, end = 0, total - 1
        status = 200
        if mode == "not-found":
            status = 404
            payload = b'{"error":"not found"}'
            end = len(payload) - 1
        elif (requested and mode != "ignore-range" and
              (not self.headers.get("If-Range") or
               self.headers.get("If-Range") == validator)):
            match = re.fullmatch(r"bytes=(\d+)-(\d*)", requested)
            if not match or int(match[1]) >= total:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{total}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            start = int(match[1])
            end = min(int(match[2]), total - 1) if match[2] else total - 1
            if start > end:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{total}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            status = 206
        stop = end + 1
        event = {"range": requested, "status": status, "bytes_sent": 0}
        with self.server.lock:
            self.server.events.append(event)
        self.send_response(status)
        self.send_header("Content-Length", str(stop - start))
        self.send_header("Content-Type", "application/json" if status == 404 else "application/octet-stream")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Accept-Ranges", "bytes")
        if validator:
            self.send_header("ETag", validator)
        if status == 206:
            range_start = start + 1 if mode == "wrong-range" else start
            self.send_header("Content-Range", f"bytes {range_start}-{end}/{total}")
        self.end_headers()
        target = time.monotonic()
        try:
            for offset in range(start, stop, CHUNK):
                data = memoryview(payload)[offset:min(offset + CHUNK, stop)]
                if mode == "shared":
                    self.server.pace_shared(len(data))
                elif mode in ("per-request", "no-validator"):
                    target += len(data) / RATE
                    time.sleep(max(0, target - time.monotonic()))
                self.wfile.write(data)
                with self.server.lock:
                    event["bytes_sent"] += len(data)
        except (BrokenPipeError, ConnectionResetError):
            pass


def digest(path):
    hasher = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(MIB), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def run(args):
    total = args.mib * MIB
    payload = random.Random(20261210).randbytes(total)
    expected_digest = hashlib.sha256(payload).hexdigest()
    report = {
        "fixture_bytes": total,
        "rate_mib_per_second": RATE / MIB,
        "sha256": expected_digest,
        "swift_version": subprocess.check_output(["swift", "--version"], text=True).strip(),
        "platform": subprocess.check_output(["sw_vers", "-productVersion"], text=True).strip(),
        "runs": [],
    }
    server = FixtureServer(payload)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    url = f"http://127.0.0.1:{server.server_port}"
    try:
        with tempfile.TemporaryDirectory(prefix="navigator-download-lab-") as temp:
            root = Path(temp)
            probe = root / "DownloadProbe"
            output = root / "download"
            subprocess.run(["swiftc", "-swift-version", "6", "-O", "-parse-as-library",
                            str(Path(__file__).with_name("DownloadProbe.swift")), "-o", str(probe)], check=True)

            def trial(mode, strategy, success=True, validator=ETAG):
                server.reset()
                output.unlink(missing_ok=True)
                result = subprocess.run([str(probe), strategy, f"{url}/{mode}", str(output),
                                         str(total), validator], capture_output=True,
                                        text=True, timeout=90)
                # Test both status and contents. No invalid file may be published.
                if success:
                    if result.returncode or not output.exists() or digest(output) != expected_digest:
                        raise AssertionError(f"{mode}/{strategy}: invalid download: {result.stderr}")
                    seconds, resume_bytes = result.stdout.strip().split()
                    elapsed = float(seconds)
                    entry = {"mode": mode, "strategy": strategy, "seconds": elapsed,
                             "mib_per_second": args.mib / elapsed, "verified_sha256": True,
                             "resume_data_bytes": int(resume_bytes) if resume_bytes != "-" else None}
                else:
                    if result.returncode != 1 or output.exists():
                        raise AssertionError(f"{mode}/{strategy}: invalid response accepted or probe crashed: {result.stderr}")
                    entry = {"mode": mode, "strategy": strategy, "rejected": True,
                             "reason": result.stderr.strip()}

                # Snapshot the actual request ranges; after cancellation a handler may
                # still be noticing the closed socket, so counts are approximate.
                with server.lock:
                    entry["requests"] = [dict(event) for event in server.events]
                if result.stderr and success:
                    entry["diagnostic"] = result.stderr.strip()
                report["runs"].append(entry)
                if success:
                    print(f"{mode:<15} {strategy:<8} {elapsed:6.3f}s "
                          f"{entry['mib_per_second']:7.2f} MiB/s "
                          f"requests={len(entry['requests'])} resume={entry['resume_data_bytes']}", flush=True)
                else:
                    print(f"{mode:<15} {strategy:<8} rejected: {entry['reason']}", flush=True)

            for mode in ("unrestricted", "shared", "per-request"):
                for _ in range(args.repeats):
                    for strategy in ("single", "split2", "split4"):
                        trial(mode, strategy)
            trial("per-request", "pause")
            trial("no-validator", "pause", validator="-")
            for mode in ("ignore-range", "wrong-range", "changed"):
                trial(mode, "split2", success=False)
            trial("not-found", "single", success=False)
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
    for mode in ("unrestricted", "shared", "per-request"):
        for strategy in ("single", "split2", "split4"):
            matching = [item["mib_per_second"] for item in report["runs"]
                        if item["mode"] == mode and item["strategy"] == strategy]
            print(f"median {mode:<13} {strategy:<8} {statistics.median(matching):.2f} MiB/s")
    if args.json:
        args.json.write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mib", type=int, default=32)
    parser.add_argument("--repeats", type=int, default=3)
    parser.add_argument("--json", type=Path, help="Optional path for the raw measurements")
    args = parser.parse_args()
    if not 8 <= args.mib <= 128 or not 1 <= args.repeats <= 5:
        parser.error("Use 8 to 128 MiB and 1 to 5 repeats")
    run(args)
