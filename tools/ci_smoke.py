"""
End-to-end test of a built UDM desktop app on a real Windows / Mac machine (used by GitHub Actions).

    python tools/ci_smoke.py <path to UDM.exe or UDM.app/Contents/MacOS/UDM>

Starts the app, downloads a real file with several connections, pauses and resumes it, tries a
YouTube video (only a warning if YouTube blocks the build machine), quits in the middle of a
download, starts the app again and checks the download continues by itself.
"""
from __future__ import annotations

import base64
import json
import os
import subprocess
import sys
import time
import urllib.request

L = "http://127.0.0.1:5757"
REPO = "https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-"
SMALL = REPO + "/releases/download/v1.0.0-beta/UDM-addon-firefox.zip"
BIG = REPO + "/releases/download/v1.0.0-beta/UDM-Windows.zip"
VIDEO = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"     # Big Buck Bunny (Blender Foundation, CC BY 3.0)
EXE = sys.argv[1]
fails: list[str] = []


def call(path, data=None, timeout=30):
    req = urllib.request.Request(L + path, data=None if data is None else json.dumps(data).encode(),
                                 headers={"X-VideoGrab": "1", "Content-Type": "application/json"},
                                 method="GET" if data is None else "POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")
        try:
            return json.loads(body)
        except ValueError:
            return {"error": f"HTTP {e.code}: {body[:200]}"}


def check(name, ok, info=""):
    print(("PASS " if ok else "FAIL ") + name, info, flush=True)
    if not ok:
        fails.append(name)


def start_app():
    p = subprocess.Popen([EXE, "--minimized"])
    for _ in range(90):
        try:
            if call("/api/ping", timeout=3).get("app") == "UDM":
                return p
        except Exception:
            pass
        time.sleep(1)
    raise SystemExit("UDM did not start")


def wait(job_id, until=("done", "error", "cancelled"), secs=180):
    j = {}
    for _ in range(secs * 2):
        j = call(f"/api/progress/{job_id}")
        if j.get("status") in until:
            break
        time.sleep(0.5)
    return j


def port_busy():
    import socket
    with socket.socket() as so:
        so.settimeout(1)
        return so.connect_ex(("127.0.0.1", 5757)) == 0


def stop_running_app(secs=90):
    """Ask whatever UDM is still running to quit, and wait until port 5757 is free again."""
    end = time.time() + secs
    while time.time() < end and port_busy():
        try:
            call("/api/quit", {})
        except Exception:
            pass
        time.sleep(3)
    if port_busy():
        print("WARN a UDM is still running on port 5757", flush=True)


def update_test():
    import hashlib
    import http.server
    import shutil
    import tempfile
    import threading
    exe = os.path.abspath(EXE)
    rel = tempfile.mkdtemp(prefix="udm-rel-")
    if sys.platform == "darwin":
        app = exe.split(".app/")[0] + ".app"
        subprocess.run(["ditto", "-c", "-k", "--keepParent", app, os.path.join(rel, "UDM-Test.zip")], check=True)
    else:
        base = os.path.dirname(exe)
        shutil.make_archive(os.path.join(rel, "UDM-Test"), "zip", os.path.dirname(base), os.path.basename(base))
    z = os.path.join(rel, "UDM-Test.zip")
    os.environ.update(UDM_UPDATE_API="http://127.0.0.1:8799/latest.json", UDM_UPDATE_ASSET="UDM-Test.zip",
                      UDM_UPDATE_PRETEND="0.0.1")         # the running app thinks it is old
    p = start_app()
    version = call("/api/ping").get("version") or "9.9.9"
    with open(os.path.join(rel, "latest.json"), "w") as f:
        json.dump({"tag_name": "v" + version, "name": "test", "html_url": "http://127.0.0.1:8799/",
                   "body": "### What's new\n- update test", "assets": [{
                       "name": "UDM-Test.zip", "size": os.path.getsize(z),
                       "digest": "sha256:" + hashlib.sha256(open(z, "rb").read()).hexdigest(),
                       "browser_download_url": "http://127.0.0.1:8799/UDM-Test.zip"}]}, f)
    handler = lambda *a, **k: http.server.SimpleHTTPRequestHandler(*a, directory=rel, **k)
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 8799), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()

    info = call("/api/update-check?force=1")
    check("update found", info.get("newer") is True and info.get("can_update") is True,
          {k: info.get(k) for k in ("version", "can_update", "why", "error")})
    r = call("/api/update-install", {}, timeout=60)
    check("update started", r.get("ok") is True, r)
    try:
        p.wait(timeout=180)
        check("old UDM quit for the update", True)
    except subprocess.TimeoutExpired:
        check("old UDM quit for the update", False)
        p.kill()
    back = False
    for _ in range(120):                      # the helper puts the new files in place and starts UDM again
        try:
            back = call("/api/ping", timeout=3).get("app") == "UDM"
        except Exception:
            pass
        if back:
            break
        time.sleep(1)
    check("UDM started again after the update", back)
    udm = os.path.join(os.path.expanduser("~"), ".udm")
    log = ""
    for _ in range(60):    # "What's new" runs 1.5 s after the window shows (a new app can be slow to open the first time)
        log = open(os.path.join(udm, "update.log"), encoding="utf-8").read() \
            if os.path.exists(os.path.join(udm, "update.log")) else ""
        if "updated " in log:
            break
        time.sleep(1)
    time.sleep(1)
    print(log, flush=True)
    check("new files put in place", "new version in place" in log)
    check("restarted version recognised the update", "updated " in log)
    settings = json.load(open(os.path.join(udm, "settings.json"), encoding="utf-8"))
    check("What's new shown (pending note cleared)", "update_pending" not in settings)
    stop_running_app()
    for k in ("UDM_UPDATE_API", "UDM_UPDATE_ASSET", "UDM_UPDATE_PRETEND"):
        os.environ.pop(k, None)
    srv.shutdown()


def main():
    p = start_app()
    print("app:", call("/api/ping"))
    check("desktop app mode", call("/api/desktop").get("desktop") is True)

    # 0. "Start UDM when I log in" writes the right startup entry for this computer, and removes it again
    def login_entry():
        if sys.platform == "win32":
            import winreg
            try:
                k = winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run")
                v = winreg.QueryValueEx(k, "UDM")[0]
                winreg.CloseKey(k)
                return v
            except FileNotFoundError:
                return None
        f = os.path.expanduser("~/Library/LaunchAgents/com.pixelmonklab.udm.plist" if sys.platform == "darwin"
                               else "~/.config/autostart/udm.desktop")
        return open(f).read() if os.path.exists(f) else None
    r = call("/api/settings", {"start_at_login": True})
    entry = login_entry()
    check("start at login: on", bool(entry) and "--minimized" in entry and "UDM" in entry, (r.get("error"), entry))
    call("/api/settings", {"start_at_login": False})
    check("start at login: off", login_entry() is None)

    # 0b. the real update check against GitHub over HTTPS (certificates must work in the packaged app)
    u = call("/api/update-check?force=1", timeout=60)
    if "rate limit" in str(u.get("error") or "").lower():
        # GitHub limits anonymous checks per IP; shared test machines hit it now and then. The app handled it fine.
        print("WARN update check: GitHub rate limit on this shared machine", u.get("error"), flush=True)
    else:
        check("update check reaches GitHub (HTTPS)", not u.get("error") and bool(u.get("version")),
              {k: u.get(k) for k in ("version", "newer", "error")})

    # 0b. a download handed over by the browser add-on: the "Save download" window waits for an answer,
    #     then it starts in the folder / name chosen there
    import tempfile
    pick = tempfile.mkdtemp(prefix="udm-picked-")
    r = call("/api/fetch", {"url": SMALL, "source": "catch"})
    cj = r.get("job_id")
    st = wait(cj, until=("asking", "queued", "downloading", "done"), secs=10).get("status")
    check("browser download asks where to save first", st == "asking", st)
    if st == "asking":
        call(f"/api/confirm/{cj}", {"action": "start", "folder": pick, "filename": "picked-name.zip", "category": "Compressed"})
        j = wait(cj)
        check("download goes to the chosen folder and name",
              j.get("status") == "done" and os.path.exists(os.path.join(pick, "picked-name.zip")),
              f"{j.get('status')} {j.get('file')}")
    act = os.path.join(os.path.expanduser("~"), ".udm", "activity.log")
    log_text = open(act, encoding="utf-8").read() if os.path.exists(act) else ""
    check("activity log records background work", "UDM started" in log_text and "download done" in log_text,
          f"{len(log_text.splitlines())} lines")

    # 1. a real file, 4 connections, pause + resume
    r = call("/api/fetch", {"url": SMALL, "connections": 4, "source": "app"})
    print("fetch:", r, flush=True)
    jid = r.get("job_id")
    time.sleep(0.4)
    call(f"/api/pause/{jid}", {})
    j = wait(jid, until=("paused", "done"), secs=30)
    call(f"/api/resume/{jid}", {})
    j = wait(jid)
    size_ok = j.get("file") and os.path.getsize(j["file"]) == j.get("size")
    check("file download (pause + resume)", j.get("status") == "done" and size_ok,
          f"{j.get('status')} {j.get('filename')} {j.get('size')} bytes {j.get('error') or ''}")
    check("download is sorted into its category folder (Compressed)",
          bool(j.get("file")) and os.path.basename(os.path.dirname(j["file"])) == "Compressed", j.get("file"))

    # 1b. the add-on's Update button: UDM finds the newest add-on on GitHub
    a = call("/api/addon-update?browser=chrome&current=0.0.1&force=1", timeout=60)
    if "rate limit" in str(a.get("error") or "").lower():
        print("WARN add-on update check: GitHub rate limit on this shared machine", flush=True)
    else:
        # (only "found the newest release": while a release is being built its files aren't attached yet)
        check("add-on update check reaches GitHub", not a.get("error") and bool(a.get("latest")),
              {k: a.get(k) for k in ("latest", "newer", "error")})

    # 2. YouTube video (warning only: YouTube often blocks build machines)
    v = call("/api/download", {"url": VIDEO, "mode": "video", "quality": "360", "start": "0:00", "end": "0:15", "source": "app"}).get("job_id")
    jv = wait(v, secs=180) if v else {}
    print(("PASS " if jv.get("status") == "done" else "WARN ") + "YouTube video:", jv.get("status"),
          jv.get("filename"), (jv.get("error") or "")[:300], flush=True)

    # 2b. a public Pinterest board is read completely: every pin, with the full-size picture address.
    #     (Only the list is read; downloading boards is tested with UDM's own files in tools/test_lists.py.)
    info = call("/api/info", {"url": "https://www.pinterest.com/wholefoods/edible-celebrations/"}, timeout=90)
    lst = info.get("list") or {}
    if lst.get("count"):
        check("Pinterest board listed", lst["count"] >= 10 and all(x["url"].startswith("https://") for x in lst["items"]),
              f"{lst['count']} pins: {lst.get('pictures')} pictures, {lst.get('videos')} videos")
    else:
        print("WARN Pinterest board couldn't be read from this machine:", info.get("error"), flush=True)

    # 2c. a YouTube playlist is listed with all its videos (warning only)
    pl = call("/api/info", {"url": "https://www.youtube.com/playlist?list=PLBB231211A4F62143"}, timeout=90)
    print(("PASS " if (pl.get("list") or {}).get("count", 0) >= 20 else "WARN ") + "YouTube playlist listed:",
          (pl.get("list") or {}).get("count"), pl.get("error") or "", flush=True)

    # 3. quit in the middle of a download, start again -> it continues by itself
    big = call("/api/fetch", {"url": BIG, "connections": 8, "source": "app"}).get("job_id")
    for _ in range(120):
        jb = call(f"/api/progress/{big}")
        if (jb.get("percent") or 0) > 3 or jb.get("status") in ("done", "error"):
            break
        time.sleep(0.5)
    before = jb.get("percent") or 0
    print("before quit:", {k: jb.get(k) for k in ("status", "percent", "size", "error")}, flush=True)
    r = call("/api/quit", {})
    check("quit request accepted", r.get("ok") is True, r)
    try:
        p.wait(timeout=40)
        check("app exits after quit", True)
    except subprocess.TimeoutExpired:
        check("app exits after quit", False)
        p.kill()
    hist = json.load(open(os.path.join(os.path.expanduser("~"), ".udm", "history.json"), encoding="utf-8"))
    saved = next((h for h in hist if h.get("id") == big), {})
    check("download paused on quit", saved.get("status") in ("paused", "done") and
          (saved.get("status") == "done" or saved.get("resume_next")), f"{saved.get('status')} {before:.0f}%")
    p = start_app()
    time.sleep(6)
    jb = call(f"/api/progress/{big}")
    check("download continues after restart", jb.get("status") in ("downloading", "connecting", "starting", "done"),
          f"{jb.get('status')} {jb.get('percent', 0):.0f}% (was {before:.0f}%)")
    jb = wait(big, secs=300)
    check("continued download completes", jb.get("status") == "done" and os.path.getsize(jb["file"]) == jb.get("size"),
          f"{jb.get('status')} {jb.get('size')} bytes")
    try:
        call("/api/quit", {})
        p.wait(timeout=40)
    except Exception as e:
        check("app quits cleanly", False, e)
        p.kill()

    # 4. self-update: offer this very build as a "newer" release, update to it, check UDM restarted fine
    update_test()

    # 5. screenshot of the window with these downloads, printed so it can be viewed from the log
    out = os.path.join(os.environ.get("RUNNER_TEMP", "."), "smoke.json")
    stop_running_app()
    try:
        subprocess.run([EXE, "--selftest", "--selftest-wait=5000", f"--selftest-out={out}"], timeout=120)
    except subprocess.TimeoutExpired:
        print("WARN window screenshot timed out", flush=True)
    shot = out.rsplit(".", 1)[0] + ".png"
    if os.path.exists(shot):
        print("SCREENSHOT-BASE64-BEGIN")
        print(base64.b64encode(open(shot, "rb").read()).decode())
        print("SCREENSHOT-BASE64-END", flush=True)

    print("FAILED:" if fails else "ALL PASSED", fails)
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
