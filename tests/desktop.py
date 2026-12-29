#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Uses the app for computers like a person, with the pretend YouTube:

    python3 tests/desktop.py out/tour.jar PICTURES COMMAND...

COMMAND starts the app: /usr/bin/openfy, Openfy.exe, or java -cp "out/lib/*" org.mcos.openfy.MainKt.
The app gets a home of its own. OPENFY_SOUND=1 plays through the computer's sound."""

import glob
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import time

import pretend


def run(command, which, tour, shots, env, source):
    options = [f"-Dopenfy.source={source}", "-Dopenfy.phone=127.0.0.1", f"-javaagent:{tour}={shots}|{which}"]
    if not os.environ.get("OPENFY_SOUND"):
        options.append("-Dopenfy.silent=1")
    log = os.path.join(shots, f"{which}.log")
    start = time.time()
    with open(log, "w") as f:
        app = subprocess.Popen(command, env={**env, "JAVA_TOOL_OPTIONS": " ".join(options)}, stdout=f, stderr=subprocess.STDOUT)
        result = os.path.join(shots, f"{which}.txt")
        try:
            while not os.path.exists(result) and time.time() < start + 900 and (app.poll() is None or time.time() < start + 20):
                time.sleep(0.5)
            code = app.wait(30)
        except subprocess.TimeoutExpired:
            code = "didn't close"
            app.kill()
    print(open(log, errors="replace").read())
    said = open(result).read() if os.path.exists(result) else "The tour never ended"
    if said != "ok" or code != 0:
        sys.exit(f"{which}: {said} (exit code {code})")


def main(tour, shots, *command):
    tour, shots = os.path.abspath(tour), os.path.abspath(shots)
    shutil.rmtree(shots, ignore_errors=True)
    os.makedirs(shots)
    server = pretend.serve(8766)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    home = tempfile.mkdtemp(prefix="openfy-home-")
    env = {**os.environ, "XDG_DATA_HOME": f"{home}/data", "XDG_CACHE_HOME": f"{home}/cache", "XDG_CONFIG_HOME": f"{home}/config", "LOCALAPPDATA": f"{home}/local", "MCOS_THEME": os.environ.get("MCOS_THEME", "dark")}
    if sys.platform == "linux":
        env["HOME"] = home
        # (Java asks the user list, not HOME)
        os.makedirs(f"{home}/config")
        with open(f"{home}/config/user-dirs.dirs", "w") as f:
            f.write(f'XDG_MUSIC_DIR="{home}/Tunes"\n')
        music = f"{home}/Tunes"
    else:
        music = os.path.expanduser("~/Music")
    run(command, "first", tour, shots, env, "http://127.0.0.1:8766")
    songs = glob.glob(f"{music}/Openfy/*.mp3")
    assert len(songs) == 1 and os.path.getsize(songs[0]) > 60 * 24000, f"{songs} in {music}"
    print("Saved", songs[0], os.path.getsize(songs[0]))
    if shutil.which("ffprobe"):
        told = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration:format_tags=title,artist", "-of", "default=nw=1", songs[0]], check=True, capture_output=True, text=True).stdout
        print(told)
        assert "title=Reggae song 1" in told and 69 < float(told.split("duration=")[1].split()[0]) < 72, told
    server.shutdown()
    server.server_close()
    run(command, "again", tour, shots, env, "http://127.0.0.1:9")
    assert not os.path.exists(songs[0]), "The MP3 is still there"
    print("Everything worked")


if __name__ == "__main__":
    main(*sys.argv[1:])
