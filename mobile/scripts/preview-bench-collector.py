"""Receives seek preview benchmark rows from the app on a CI simulator or emulator.

Usage: preview-bench-collector.py OUTPUT PORT

The app POSTs one JSON object per request to /row. Each row is appended to
OUTPUT as one line. This runs apart from the media origin, so the rows do not
count as origin connections or share its bandwidth cap.
"""
import http.server
import json
import pathlib
import sys
import threading

output = pathlib.Path(sys.argv[1])
port = int(sys.argv[2])
lock = threading.Lock()


class Collector(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length)
        try:
            row = json.loads(body)
        except ValueError:
            self.send_error(400)
            return
        line = json.dumps(row, separators=(",", ":"))
        with lock, output.open("a") as handle:
            handle.write(line + "\n")
        print(line, flush=True)
        self.send_response(204)
        self.send_header("Content-Length", "0")
        self.end_headers()


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True


Server(("127.0.0.1", port), Collector).serve_forever()
