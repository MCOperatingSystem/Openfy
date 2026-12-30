#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Uses the app like a person, on a running Android (an emulator in CI):

    python3 tests/e2e.py FOLDER_WITH_APKS FOLDER_FOR_PICTURES

The test build (openfy-test.apk) with a pretend YouTube does everything; the release build
(openfy-N.N.N.apk) is opened and searches the real one."""

import glob
import json
import os
import re
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import pretend  # noqa: E402

APKS, SHOTS = (os.path.abspath(p) for p in sys.argv[1:3])
APP = "org.mcos.openfy.test"


def adb(*args, ok=True):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=180)
    if ok and r.returncode:
        raise AssertionError(f"adb {args}: {r.stderr.decode()} {r.stdout.decode()}")
    return r.stdout


def shot(name):
    os.makedirs(SHOTS, exist_ok=True)
    with open(os.path.join(SHOTS, name + ".png"), "wb") as f:
        f.write(adb("exec-out", "screencap", "-p"))


def screen():
    """[(words, (x1, y1, x2, y2))] of what's on the screen now."""
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", ok=False)
    raw = adb("exec-out", "cat", "/sdcard/ui.xml", ok=False)
    adb("shell", "rm", "-f", "/sdcard/ui.xml", ok=False)
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        return []
    found = []

    def walk(node, around):
        at = tuple(map(int, re.findall(r"-?\d+", node.get("bounds", ""))))
        # (Android 11 says that some texts are nowhere, such as those of the tabs: they're in the button around them)
        if len(at) != 4 or at[2] <= at[0] or at[3] <= at[1]:
            at = around
        found.extend((words, at) for words in (node.get("text"), node.get("content-desc")) if words)
        for child in node:
            walk(child, at)

    walk(root, (0, 0, 0, 0))
    # (Android's own home screen can hang on a slow emulator: wait for it. Openfy hanging still fails)
    wait = [at for t, at in found if t == "Wait"]
    if wait and any(t in ("Pixel Launcher isn't responding", "System UI isn't responding", "Process system isn't responding") for t, _ in found):
        touch(wait[0])
        return []
    return found


def crashed():
    crash = adb("logcat", "-b", "crash", "-d").decode(errors="replace")
    if "org.mcos.openfy" in crash:
        raise AssertionError("Openfy crashed:\n" + crash)
    hung = [l for l in adb("logcat", "-b", "events", "-d", "-s", "am_anr", ok=False).decode(errors="replace").splitlines() if "org.mcos.openfy" in l]
    if hung:
        raise AssertionError("Openfy hung:\n" + "\n".join(hung))


def see(*words, timeout=90):
    """Waits for a text that is (or, with a * at its end, begins with) one of these; returns where it is."""
    end = time.time() + timeout
    seen = []
    while time.time() < end:
        seen = screen()
        for w in words:
            for text, at in seen:
                a, b = text.lower(), w.lower()
                if a == b or (b.endswith("*") and a.startswith(b[:-1])):
                    return at
        crashed()
        time.sleep(0.5)
    raise AssertionError(f"Never saw {words}. On the screen: {[t for t, _ in seen]}")


def touch(at):
    adb("shell", "input", "tap", str((at[0] + at[2]) // 2), str((at[1] + at[3]) // 2))


def tap(*words, **kw):
    touch(see(*words, **kw))


def write(field, words):
    """Types into a field (again, when a slow emulator wasn't ready for it: then letters are missing)."""
    for _ in range(3):
        tap(field)
        adb("shell", "input", "text", words.replace(" ", "%s"))
        end = time.time() + 15
        while time.time() < end:
            now = [t for t, _ in screen()]
            if words in now:
                return
            time.sleep(0.5)
        print(f"{words} isn't in {field}: {now}", flush=True)
        part = max((t for t in now if t and t != field and set(t) <= set(words)), key=len, default="")
        adb("shell", "input", "keyevent", "123", *["67"] * len(part))  # (the end, and back)
    raise AssertionError(f"Couldn't type {words}")


def go(button, there):
    """Presses a button that leads to another screen (again, like a person, when a slow emulator missed it)."""
    for _ in range(3):
        tap(button)
        try:
            return see(there, timeout=15)
        except AssertionError as e:
            print(f"{button} at {see(button)} did nothing: {str(e)[:200]}", flush=True)
    raise AssertionError(f"{button} doesn't lead to {there}")


def library():
    raw = adb("exec-out", "run-as", APP, "cat", "files/library.json", ok=False)
    try:
        return json.loads(raw)
    except ValueError:
        return {"events": [], "songs": [], "playlists": [], "downloads": {}}


def until(what, check, timeout=90):
    end = time.time() + timeout
    while time.time() < end:
        got = check()
        if got:
            return got
        crashed()
        time.sleep(1)
    raise AssertionError(f"Never happened: {what}. Library: {json.dumps(library())[:1500]}")


def happened(kind):
    return [e for e in library()["events"] if e[1] == kind]


def playing():
    """Whether Android says that Openfy's music is on."""
    out = adb("shell", "dumpsys", "media_session").decode(errors="replace")
    part = out[out.find(APP):] if APP in out else ""
    return re.search(r"state=PlaybackState \{state=(PLAYING\(3\)|3)", part) is not None


def session():
    """What Android knows about Openfy's player: (state and position, title)."""
    out = adb("shell", "dumpsys", "media_session").decode(errors="replace")
    part = out[out.find(APP):] if APP in out else ""
    state = re.search(r"state=PlaybackState \{[^}]*?actions", part)
    title = re.search(r"description=(.*? song \d+)", part)
    return state and state[0], title and title[1]


def main():
    for genre in range(len(pretend.GENRES)):  # (now, so that the app doesn't wait for them)
        pretend.audio(genre)
    server = pretend.serve()
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("logcat", "-c", ok=False)
    adb("logcat", "-b", "events", "-c", ok=False)
    # (Android's own home screen hangs now and then on a slow emulator, and its message would cover Openfy; crashed() sees when Openfy hangs)
    adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
    adb("install", "-r", "-g", os.path.join(APKS, "openfy-test.apk"))
    adb("shell", "am", "start", "-W", "-n", f"{APP}/org.mcos.openfy.MainActivity")
    see("Start the DJ")
    shot("1-home")
    go("Library", "Liked songs")
    go("Search", "Songs or artists")
    go("Home", "Start the DJ")

    print("The quiz: a creator, then ratings (loves techno and blues)", flush=True)
    tap("Find my taste")
    write("Type a name", "Blues")
    tap("Blues artist 0")
    see("Remove Blues artist 0", "You like:")
    shot("2-creators")
    adb("shell", "input", "keyevent", "4") if any("keyboard" in t.lower() for t, _ in screen()) else None
    tap("Next")
    see("Which songs do you love? The DJ looks for more like them.")
    write("Type a song", "Trance song 7")
    tap("Love Trance song 7")
    until("the song they love", lambda: happened("LIKED"))
    see("Remove Trance song 7")
    shot("2-songs")
    adb("shell", "input", "keyevent", "4") if any("keyboard" in t.lower() for t, _ in screen()) else None
    tap("Next")
    see("What kinds of music do you like?")
    tap("Film music")
    tap("Game music")
    shot("2-kinds")
    if not any(t == "Next" for t, _ in screen()):  # (below, on a small screen)
        adb("shell", "input", "swipe", "200", "900", "200", "300", "400")
    tap("Next")
    see("What do you never want to hear?")
    tap("Hip hop, rap")
    shot("2-never")
    if not any(t == "Next" for t, _ in screen()):
        adb("shell", "input", "swipe", "200", "900", "200", "300", "400")
    tap("Next")
    asked = []
    for n in range(8):
        see("How much do you like it?")
        # (looked at once more until it's there: a slow emulator sometimes says nothing about its screen)
        title = until("a song's name", lambda: next((t for t, _ in screen() if re.fullmatch(r".+ song \d+", t)), None))
        asked.append(title.split(" song ")[0])
        if n == 1:
            until("the song plays", playing)
            shot("3-rating")
        tap("9" if asked[-1] in ("Techno", "Blues") else "3")
        until("the rating is kept", lambda n=n: len(happened("RATED")) == n + 1)
    print("asked:", asked, flush=True)
    assert "Hip hop" not in asked and len(set(asked)) >= 7 and {"Blues", "Soundtrack", "Video games"} <= set(asked), asked
    tap("Start the DJ now")
    see("Rate this song", timeout=240)
    until("the DJ plays", playing)
    tap("Close the player")
    # (on a small screen it's further down)
    adb("shell", "input", "swipe", "500", "1700", "500", "900", "400")
    tap("Make a playlist of 25 songs")
    start = time.time()
    time.sleep(10)
    print(adb("shell", "top", "-b", "-n", "1", "-m", "12").decode(errors="replace"), flush=True)
    see("Made for you", timeout=240)
    print(f"the playlist took {time.time() - start:.0f} s", flush=True)
    made = until("a playlist", lambda: library()["playlists"])[0]
    assert len(made["songs"]) == 25, made
    tap("Play all")
    until("the playlist plays", playing)
    shot("4-playlist")
    # (the songs of the quiz; on Wi-Fi more, and slow emulators are still busy with them now)
    heard = until("the DJ listened to the quiz's songs", lambda: (h := [s for s in library()["songs"] if s["sound"]]) and len(h) >= 8 and h, timeout=300)
    print(adb("logcat", "-d", "-s", "Openfy").decode(errors="replace")[-1500:], flush=True)
    print(f"the DJ listened to {len(heard)} songs", flush=True)

    print("The DJ: skipping, finishing", flush=True)
    go("Home", "Start the DJ")
    tap("Start the DJ")
    until("the DJ plays", playing)
    see("Rate this song")
    write("Tell the DJ", "more reggae")
    adb("shell", "input", "keyevent", "66")
    see("Forget more reggae")
    see("Forget never hip hop")
    shot("5-dj")
    adb("shell", "input", "swipe", "500", "1800", "500", "600", "400")
    see("Up next")
    until("a song they wished for comes next", lambda: any("You wished: more reggae" in t for t, _ in screen()), timeout=240)
    shot("5-wish")
    adb("shell", "input", "swipe", "500", "600", "500", "1900", "300")
    write("Tell the DJ", "play reggae song 7")
    adb("shell", "input", "keyevent", "66")
    see("Forget more Reggae song 7")
    adb("shell", "input", "swipe", "500", "1800", "500", "600", "400")
    until("the song they asked for comes next", lambda: any("You asked for Reggae song 7" in t for t, _ in screen()), timeout=120)
    adb("shell", "input", "swipe", "500", "600", "500", "1900", "300")
    tap("Skip")
    skipped = until("the skip is noticed", lambda: happened("SKIPPED"))
    assert len(skipped) == 1 and skipped[0][2] < 0.9, skipped
    until("the next song is there", lambda: not any(t.startswith("The DJ is choosing") for t, _ in screen()), timeout=240)
    until("it goes on playing", playing)
    time.sleep(5)
    # drag the position close to the end and let the song finish
    x1, y1, x2, y2 = next(at for t, at in screen() if t == "0:00" or re.fullmatch(r"0:\d\d", t))
    width = int(re.search(r"(\d+)x", adb("shell", "wm", "size").decode())[1])
    y = y1 - (y2 - y1)
    adb("shell", "input", "swipe", str(width // 4), str(y), str(int(width * 0.89)), str(y), "600")
    ended = session()[1]
    until("the finished song is noticed", lambda: happened("FINISHED"), timeout=60)
    assert len(happened("SKIPPED")) == 1
    # (on a slow emulator the DJ may still be choosing it; then "next" would mean that one)
    until("the next song plays", lambda: playing() and (now := session()[1]) and now != ended, timeout=240)
    print("before the headphone button:", ended, session(), flush=True)

    print("With the screen off, and an address that stopped working", flush=True)
    pretend.EXPIRED.update(pretend.GIVEN)
    if int(adb("shell", "getprop", "ro.build.version.sdk")) <= 30:
        # (Android 11's "cmd media_session dispatch" leaves out who sends it, which no headphones do, and
        # typed keys only arrive with the screen on)
        adb("shell", "input", "keyevent", "87")
        adb("shell", "input", "keyevent", "223")
    else:
        adb("shell", "input", "keyevent", "223")
        time.sleep(3)
        adb("shell", "cmd", "media_session", "dispatch", "next")
    try:
        until("headphone buttons work", lambda: len(happened("SKIPPED")) == 2)
    except AssertionError:
        print("after it:", session(), [e[1:3] for e in library()["events"][-4:]], flush=True)
        raise
    time.sleep(8)
    assert playing(), "The music stopped with the screen off"
    adb("shell", "input", "keyevent", "224")
    adb("shell", "wm", "dismiss-keyguard")

    print("Search, heart and MP3", flush=True)
    tap("Close the player")
    go("Search", "Songs or artists")
    write("Songs or artists", "Jazz song 12")
    adb("shell", "input", "keyevent", "66")
    tap("More for Jazz song 12")
    tap("Like")
    until("the heart is kept", lambda: len(happened("LIKED")) == 2)
    tap("More for Jazz song 12")
    tap("Rate from 1 to 10")
    tap("8")
    until("the rating is kept", lambda: happened("RATED")[-1][2] == 8)
    tap("More for Jazz song 12")
    see("Your rating: 8 of 10")
    shot("6-menu")
    tap("Download as MP3")
    until("the MP3 is ready", lambda: library()["downloads"], timeout=180)
    subprocess.run(["adb", "pull", "/sdcard/Music/Openfy/Jazz artist 4 - Jazz song 12.mp3", "/tmp/song.mp3"], check=True)
    info = json.loads(subprocess.run(["ffprobe", "-v", "error", "-show_format", "-show_streams", "-of", "json", "/tmp/song.mp3"], capture_output=True, check=True).stdout)
    print(info["format"], flush=True)
    assert abs(float(info["format"]["duration"]) - pretend.SECONDS) < 1.5
    assert info["format"]["tags"]["title"] == "Jazz song 12" and info["format"]["tags"]["artist"] == "Jazz artist 4"
    assert {s["codec_name"] for s in info["streams"]} >= {"mp3", "mjpeg"}

    print("A playlist that never ends", flush=True)
    tap("More for Jazz song 12")
    tap("Add to playlist")
    tap("New playlist")
    write("Name", "Evening")
    tap("Save")
    until("the playlist", lambda: any(p["name"] == "Evening" for p in library()["playlists"]))
    adb("shell", "input", "keyevent", "4") if any("keyboard" in t.lower() for t, _ in screen()) else None
    go("Library", "Evening")
    tap("Evening")
    tap("Play all")
    evening = lambda: next(p for p in library()["playlists"] if p["name"] == "Evening")
    grown = until("the DJ adds songs to it", lambda: len((p := evening())["songs"]) >= 2 and p, timeout=240)
    assert len(grown["byDj"]) == len(grown["songs"]) - 1 and grown["songs"][0] not in grown["byDj"], grown
    until("they say so", lambda: any(t.endswith("Added by the DJ") for t, _ in screen()))
    shot("7-never-ending")

    print("A downloaded playlist", flush=True)
    adb("shell", "input", "keyevent", "4")
    go("Downloads", "Jazz song 12")
    tap("Jazz song 12")  # (something else plays now, so the DJ's songs in the playlist stay)
    adb("shell", "input", "keyevent", "4")
    tap("Evening")
    tap("Download playlist")
    until("all of it is downloaded", lambda: len(evening()["songs"]) > 1 and set(evening()["songs"]) <= set(library()["downloads"]), timeout=400)
    see("All songs are downloaded.*")
    shot("7-downloaded")
    tap("Download playlist")
    tap("Delete them")
    until("only the person's own download is left", lambda: len(library()["downloads"]) == 1)
    files = adb("shell", "ls", "/sdcard/Music/Openfy").decode().strip().splitlines()
    assert files == ["Jazz artist 4 - Jazz song 12.mp3"], files

    print("Moods", flush=True)
    adb("shell", "input", "keyevent", "4")
    go("Home", "Start the DJ")
    tap("Create a new mood")
    write("Name", "Party")
    tap("Save")
    until("the new mood", lambda: library().get("mood", 0) > 1 << 32)
    adb("shell", "input", "keyevent", "4") if any("keyboard" in t.lower() for t, _ in screen()) else None
    see("Your DJ for Party")
    see("This DJ knows nothing*")
    shot("7-moods")
    tap("Main")
    until("the first mood again", lambda: library().get("mood") == 0)
    see("Learned from*")

    print("In sync with a computer", flush=True)
    home = tempfile.mkdtemp()
    adb("forward", "tcp:47823", "tcp:47823")
    with open(os.path.join(home, "log.txt"), "w") as log:
        computer = subprocess.Popen(["java", "-jar", os.path.join(APKS, "computer.jar"), home], stdout=log, stderr=subprocess.STDOUT)
    said = lambda: open(os.path.join(home, "log.txt")).read()
    theirs = lambda: json.load(open(os.path.join(home, "library.json")))
    try:
        # (it's further down on Home)
        for _ in range(5):
            if any(t == "Sync with your computer" for t, _ in screen()):
                break
            adb("shell", "input", "swipe", "500", "1500", "500", "700", "300")
            time.sleep(1)
        go("Sync with your computer", "Does Test computer show this number?")
        number = until("the computer's number", lambda: re.search(r"NUMBER (\d{6})", said()))[1]
        see(f"{number[:3]} {number[3:]}")
        shot("8-sync-number")
        tap("Yes, it's the same")
        see("In sync")
        shot("8-sync")
        names = lambda lib: {p["name"] for p in lib["playlists"]}
        until("both have the same playlists", lambda: names(library()) == names(theirs()) >= {"Evening", "Made for you", "From the computer"})
        assert {m["name"] for m in theirs()["moods"]} == {"Main", "Party"}, theirs()["moods"]
        until("both know the same", lambda: {tuple(e) for e in theirs()["events"]} == {tuple(e) for e in library()["events"]})
        assert sum(bool(s["sound"]) for s in theirs()["songs"]) >= 8
        # what's done on the phone now gets to the computer by itself
        go("Library", "From the computer")
        tap("From the computer")
        tap("More for Computer song")
        tap("Rate from 1 to 10")
        tap("10")
        until("the rating on the computer", lambda: any(e[0] == "computer001" and e[1] == "RATED" and e[2] == 10 for e in theirs()["events"]))
    finally:
        computer.kill()
        print(said()[-3000:], flush=True)

    print("Without internet, and after a restart", flush=True)
    adb("shell", "am", "force-stop", APP)
    server.shutdown()
    server.server_close()
    adb("shell", "am", "start", "-W", "-n", f"{APP}/org.mcos.openfy.MainActivity")
    go("Library", "Made for you")
    shot("8-library")
    tap("Downloads")
    tap("Jazz song 12")
    until("the download plays offline", playing)
    crashed()


def real():
    """The release build and the real YouTube. YouTube may refuse data centres, so only a crash fails."""
    app = "org.mcos.openfy"
    adb("shell", "am", "force-stop", APP)
    adb("install", "-r", "-g", next(p for p in glob.glob(os.path.join(APKS, "openfy-*.apk")) if "test" not in p))
    adb("shell", "am", "start", "-W", "-n", f"{app}/.MainActivity")
    see("Start the DJ")
    go("Search", "Songs or artists")
    write("Songs or artists", "daft punk one more time")
    adb("shell", "input", "keyevent", "66")
    try:
        see("Daft Punk*", timeout=40)
        shot("8-real-search")
        tap("One More Time*")
        time.sleep(15)
        shot("9-real-playing")
        out = adb("shell", "dumpsys", "media_session").decode(errors="replace")
        print("REAL YOUTUBE: found; playing:", re.findall(r"state=PlaybackState \{state=[^,]+, position=\d+", out), flush=True)
    except AssertionError as e:
        shot("8-real-search")
        print("REAL YOUTUBE:", e, flush=True)
    crashed()
    print(adb("logcat", "-d", "-s", "Openfy").decode(errors="replace")[-3000:], flush=True)


try:
    main()
    real()
except BaseException:
    shot("failed")
    print(adb("logcat", "-d", "-s", "Openfy", "ExoPlayerImplInternal").decode(errors="replace")[-6000:], flush=True)
    raise
print("Everything works")
