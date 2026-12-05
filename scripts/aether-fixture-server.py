"""Small HTTP byte-range origin for generated CI media fixtures.

Optional environment variables simulate a remote origin:
FIXTURE_CONNECT_MS (first request on a connection), FIXTURE_LATENCY_MS
(every request) and FIXTURE_BYTES_PER_SECOND (per connection).
FIXTURE_TOTAL_BYTES_PER_SECOND caps all connections together, as a home
downlink does. FIXTURE_VALIDATOR=0 omits ETag and Last-Modified, as some
debrid CDNs do. GET /__stats returns connections, requests and bytes served;
/__stats?reset=1 also sets them to zero.
A query string is ignored, so a test can give each run its own URL.
"""
import email.utils
import http.server
import json
import os
import pathlib
import re
import sys
import threading
import time

root = pathlib.Path(sys.argv[1])
port = int(sys.argv[2])
CONNECT = int(os.environ.get("FIXTURE_CONNECT_MS", "0")) / 1000
LATENCY = int(os.environ.get("FIXTURE_LATENCY_MS", "0")) / 1000
RATE = int(os.environ.get("FIXTURE_BYTES_PER_SECOND", "0"))
TOTAL = int(os.environ.get("FIXTURE_TOTAL_BYTES_PER_SECOND", "0"))
VALIDATOR = os.environ.get("FIXTURE_VALIDATOR", "1") != "0"
LOCK = threading.Lock()
STATS = {"connections": 0, "requests": 0, "bytes": 0}
# When the shared downlink is free again, in time.monotonic() seconds.
SHARED = [0.0]
NAME = re.compile(r"/[A-Za-z0-9-]+\.mkv")


class FixtureHandler(http.server.BaseHTTPRequestHandler):
    # Keep-alive makes connection setup a cost paid once, as with a real CDN.
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def setup(self):
        super().setup()
        with LOCK:
            STATS["connections"] += 1

    def stats(self):
        with LOCK:
            body = json.dumps(STATS).encode()
            if "reset=1" in self.path:
                for key in STATS:
                    STATS[key] = 0
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def pace(self, size):
        """Sleeps for the per-connection rate and the shared downlink."""
        wait = size / RATE if RATE else 0
        if TOTAL:
            now = time.monotonic()
            with LOCK:
                start = max(now, SHARED[0])
                SHARED[0] = start + size / TOTAL
            wait = max(wait, start + size / TOTAL - now)
        if wait > 0:
            time.sleep(wait)

    def serve(self, send_body):
        name = self.path.split("?", 1)[0]
        if name == "/__stats":
            self.stats()
            return
        path = root / name.removeprefix("/")
        if not NAME.fullmatch(name) or not path.is_file():
            self.send_error(404)
            return
        if not getattr(self, "connected", False):
            self.connected = True
            time.sleep(CONNECT)
        time.sleep(LATENCY)
        with LOCK:
            STATS["requests"] += 1
        stat = path.stat()
        size = stat.st_size
        start, end = 0, size - 1
        status = 200
        if header := self.headers.get("Range"):
            match = re.fullmatch(r"bytes=(\d+)-(\d*)", header)
            if not match:
                self.send_error(416)
                return
            start = int(match[1])
            end = min(end, int(match[2])) if match[2] else end
            if start > end:
                self.send_error(416)
                return
            status = 206
        self.send_response(status)
        self.send_header("Content-Type", "video/x-matroska")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        if VALIDATOR:
            self.send_header("ETag", f'"{stat.st_mtime_ns:x}-{size:x}"')
            self.send_header("Last-Modified", email.utils.formatdate(stat.st_mtime, usegmt=True))
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if send_body:
            with path.open("rb") as source:
                source.seek(start)
                remaining = end - start + 1
                while remaining:
                    chunk = source.read(min(65536, remaining))
                    try:
                        self.wfile.write(chunk)
                    except (BrokenPipeError, ConnectionResetError):
                        self.close_connection = True
                        break
                    remaining -= len(chunk)
                    with LOCK:
                        STATS["bytes"] += len(chunk)
                    if RATE or TOTAL:
                        self.pace(len(chunk))

    def do_HEAD(self):
        self.serve(False)

    def do_GET(self):
        self.serve(True)


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True


Server(("127.0.0.1", port), FixtureHandler).serve_forever()
