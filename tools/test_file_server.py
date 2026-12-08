"""Test web server for the Android emulator test (reached from the emulator as 10.0.2.2:8765).

/big.bin      a random file with resume (Range) support, sent slowly so pausing can be tested
/busy.bin     the same file, but answers "429 Too Many Requests" when more than 2 connections are open
"""
import http.server
import os
import re
import sys
import threading
import time

FILE = sys.argv[1]
SIZE = os.path.getsize(FILE)
RATE = 1_500_000            # bytes per second per connection
open_conns = 0
lock = threading.Lock()


class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def do_GET(self):
        global open_conns
        if self.path not in ("/big.bin", "/busy.bin"):
            self.send_error(404); return
        with lock:
            if self.path == "/busy.bin" and open_conns >= 2:
                self.send_response(429); self.send_header("Retry-After", "1")
                self.send_header("Content-Length", "0"); self.end_headers(); return
            open_conns += 1
        try:
            start, end = 0, SIZE - 1
            m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
            if m:
                start = int(m[1]); end = int(m[2]) if m[2] else SIZE - 1
                self.send_response(206)
                self.send_header("Content-Range", f"bytes {start}-{end}/{SIZE}")
            else:
                self.send_response(200)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Disposition", 'attachment; filename="big.bin"')
            self.send_header("Content-Length", str(end - start + 1))
            self.end_headers()
            with open(FILE, "rb") as f:
                f.seek(start)
                left = end - start + 1
                while left > 0:
                    chunk = f.read(min(64 * 1024, left))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    left -= len(chunk)
                    time.sleep(len(chunk) / RATE)
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            with lock:
                open_conns -= 1


http.server.ThreadingHTTPServer(("0.0.0.0", 8765), H).serve_forever()
