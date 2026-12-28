#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""A pretend YouTube for the test build of the app (app/src/debug): python3 tests/pretend.py

Every genre has 40 songs of 70 seconds with a sound of its own, as WebM/Opus or M4A/AAC like the
real one. Sound is only given out in pieces of at most 1 MB, and an address stops working after a
while, as on YouTube."""

import functools
import http.server
import json
import os
import random
import re
import subprocess
import tempfile
import threading
import time
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
GENRES = re.findall(r'Genre\("([^"]+)"', open(os.path.join(HERE, "../core/src/main/kotlin/org/mcos/openfy/Song.kt")).read())
SECONDS = 70
SONGS = {f"g{g:02}n{n:03}xxxx": {"id": f"g{g:02}n{n:03}xxxx", "title": f"{name} song {n}", "artist": f"{name} artist {n % 8}", "seconds": SECONDS}
         for g, name in enumerate(GENRES) for n in range(40)}
FILES = tempfile.mkdtemp()
EXPIRED = set()  # tests put addresses here
GIVEN = []


LOCK = threading.Lock()


def audio(genre):
    with LOCK:
        return make(genre)


@functools.lru_cache(None)
def make(genre):
    path = os.path.join(FILES, f"{genre}.{'webm' if genre % 2 else 'm4a'}")
    tone = 110 * 2 ** (genre / 6)
    sound = f"aevalsrc='0.4*sin(2*PI*{tone}*t)*exp(-3*mod(t*{1 + genre % 4}\\,1))+0.1*sin(2*PI*{tone * 1.5}*t):d={SECONDS}:s=48000'"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", sound, "-ac", "2",
                    *(["-c:a", "libopus"] if genre % 2 else ["-c:a", "aac", "-movflags", "+faststart"]), "-b:a", "128k", path], check=True)
    with open(path, "rb") as f:
        return f.read()


@functools.lru_cache(None)
def cover(genre):
    path = os.path.join(FILES, f"{genre}.jpg")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"color=0x{(genre * 9377 + 0x305070) & 0xffffff:06x}:s=320x180", "-frames:v", "1", path], check=True)
    with open(path, "rb") as f:
        return f.read()


class Pretend(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def send(self, code, body, kind="application/json", **headers):
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for k, v in headers.items():
            self.send_header(k.replace("_", "-"), v)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        what, q = url.path.strip("/"), urllib.parse.parse_qs(url.query).get("q", [""])[0]
        songs = list(SONGS.values())
        if what == "search":
            words = q.lower().split()
            out = [s for s in songs if all(w in f"{s['title']} {s['artist']}".lower() for w in words)][:20]
        elif what == "creators":
            out = sorted({s["artist"] for s in songs if q.lower() in s["artist"].lower()})[:6]
        elif what == "genre":
            out = [s for i, s in SONGS.items() if i[1:3] == f"{GENRES.index(q):02}"]
        elif what == "similar":
            out = [s for i, s in SONGS.items() if i[1:3] == q[1:3]][:20] + random.sample(songs, 5)
        elif what == "audio":
            out = [f"http://{self.headers['Host']}/file?q={q}&t={time.time()}"]
            GIVEN.append(out[0])
        elif what == "cover":
            return self.send(200, cover(int(q[1:3])), "image/jpeg")
        elif what == "file":
            if any(self.path in e for e in EXPIRED):
                return self.send(403, b"")
            data = audio(int(q[1:3]))
            asked = re.fullmatch(r"bytes=(\d+)-(\d+)", self.headers.get("Range", ""))
            if not asked or int(asked[2]) - int(asked[1]) >= 1 << 20:
                return self.send(400, b"ask for pieces")
            a, b = int(asked[1]), min(int(asked[2]), len(data) - 1)
            if a >= len(data):
                return self.send(416, b"")
            return self.send(206, data[a:b + 1], "audio/webm" if int(q[1:3]) % 2 else "audio/mp4", Content_Range=f"bytes {a}-{b}/{len(data)}")
        else:
            return self.send(404, b"")
        self.send(200, json.dumps(out).encode())


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):
        pass  # (the app stops reading in the middle of a song all the time)


def serve(port=8765):
    return Server(("0.0.0.0", port), Pretend)


if __name__ == "__main__":
    serve().serve_forever()
