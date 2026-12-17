"""
UDM - download YouTube, Instagram and Pinterest videos (and much more) in one place.

Run:  python app.py      -> opens http://127.0.0.1:5757 in your browser
      python app.py --fix-old   -> convert old downloads so QuickTime / Preview can play them
"""
from __future__ import annotations

import ipaddress
import json
import os
import secrets
import socket
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
import uuid
import webbrowser
from pathlib import Path

# Use certifi's certificates (fixes CERTIFICATE_VERIFY_FAILED on macOS python.org installs)
try:
    import certifi
    os.environ.setdefault("SSL_CERT_FILE", certifi.where())
    os.environ.setdefault("REQUESTS_CA_BUNDLE", certifi.where())
except ImportError:
    pass


# Windows: run helper programs (ffmpeg ...) without flashing a black console window
NO_WINDOW = {"creationflags": getattr(subprocess, "CREATE_NO_WINDOW", 0)} if os.name == "nt" else {}
FROZEN = getattr(sys, "frozen", False)          # True when running as UDM.exe
BUNDLE = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
ENGINE_DIR = Path.home() / ".udm" / "engine"
ACTIVITY_FILE = Path.home() / ".udm" / "activity.log"
_ACT_LOCK = threading.Lock()


def activity(event: str, **info) -> None:
    """Background activity log: one line per thing UDM does on its own (engine checks and updates, update checks,
    downloads started / finished / failed / retried, add-on hand-overs ...). Stays on this computer, never holds
    cookies or logins; kept small (2 MB, one old copy). Help > Activity log opens it."""
    try:
        info = {k: v for k, v in info.items() if v not in (None, "") and k.lower() not in ("cookie", "cookies", "headers")}
        line = time.strftime("%Y-%m-%d %H:%M:%S") + "  " + event + ("  " + json.dumps(info, ensure_ascii=False, default=str) if info else "")
        with _ACT_LOCK:
            ACTIVITY_FILE.parent.mkdir(parents=True, exist_ok=True)
            if ACTIVITY_FILE.exists() and ACTIVITY_FILE.stat().st_size > 2_000_000:
                ACTIVITY_FILE.replace(ACTIVITY_FILE.with_suffix(".old.log"))
            with ACTIVITY_FILE.open("a", encoding="utf-8") as f:
                f.write(line + "\n")
    except Exception:
        pass


ENGINE_CHECK_EVERY = 3600          # at start: at most once an hour; while running: every 3 hours (engine_watch)
_ENGINE = {"pending": None, "checked": 0.0}


def _engine_activate() -> bool:
    try:
        d = ENGINE_DIR / (ENGINE_DIR / "current.txt").read_text().strip()
        if (d / "yt_dlp" / "__init__.py").exists():
            sys.path[:] = [p for p in sys.path if not p.startswith(str(ENGINE_DIR))]
            sys.path.insert(0, str(d))
            return True
    except Exception:
        pass
    return False


def fetch_latest_engine(force: bool = False) -> str | None:
    """UDM.exe / UDM.app only: make sure the newest download engine (yt-dlp + yt-dlp-ejs) is on disk.
    Sites change often, so UDM keeps it current by itself - no question to the user.
    Every download is checked against its SHA-256 from PyPI. Returns the new version if one was installed."""
    if not FROZEN or os.environ.get("VIDEOGRAB_NO_UPDATE"):
        return None
    import hashlib, io, json as _json, ssl, urllib.request, zipfile
    ENGINE_DIR.mkdir(parents=True, exist_ok=True)
    current, stamp = ENGINE_DIR / "current.txt", ENGINE_DIR / "checked"
    if not force and stamp.exists() and time.time() - stamp.stat().st_mtime < ENGINE_CHECK_EVERY:
        return None
    try:
        ctx = ssl.create_default_context(cafile=os.environ.get("SSL_CERT_FILE"))

        def pypi(name, version=None):
            url = f"https://pypi.org/pypi/{name}/{version + '/' if version else ''}json"
            with urllib.request.urlopen(url, timeout=8, context=ctx) as r:
                return _json.load(r)

        def fetch_wheel(meta, into, top):
            w = next(u for u in meta["urls"] if u["packagetype"] == "bdist_wheel" and u["filename"].endswith("-none-any.whl"))
            with urllib.request.urlopen(w["url"], timeout=90, context=ctx) as r:
                data = r.read()
            if hashlib.sha256(data).hexdigest() != w["digests"]["sha256"]:
                raise ValueError(f"checksum mismatch for {w['filename']}")
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                for n in z.namelist():
                    if n.startswith(top + "/"):
                        z.extract(n, into)

        meta = pypi("yt-dlp")
        ver = meta["info"]["version"]
        target = ENGINE_DIR / ver
        installed = None
        if not (target / "yt_dlp" / "__init__.py").exists():
            print(f"  Updating the download engine to {ver} ...", flush=True)
            tmp = ENGINE_DIR / (ver + ".tmp")
            shutil.rmtree(tmp, ignore_errors=True)
            fetch_wheel(meta, tmp, "yt_dlp")
            # the YouTube helper scripts must match this yt-dlp version
            req = [r for r in (meta["info"].get("requires_dist") or []) if r.startswith("yt-dlp-ejs")]
            m = re.search(r"==\s*([\w.]+)", req[0]) if req else None
            if m:
                fetch_wheel(pypi("yt-dlp-ejs", m.group(1)), tmp, "yt_dlp_ejs")
            shutil.rmtree(target, ignore_errors=True)
            tmp.rename(target)
            installed = ver
        prev = current.read_text().strip() if current.exists() else ""
        current.write_text(ver)
        stamp.write_text(ver)
        for old in ENGINE_DIR.iterdir():
            if old.is_dir() and old.name not in (ver, prev):     # keep the running one until it's swapped
                shutil.rmtree(old, ignore_errors=True)
        activity("engine check", newest=ver, installed=installed, forced=force or None)
        return installed or (ver if prev and prev != ver else None)
    except Exception as e:
        activity("engine check failed", error=str(e)[:200])
        print(f"  (Couldn't check for engine updates: {e}. Using the engine UDM already has.)", flush=True)
        return None


def use_latest_engine():
    fetch_latest_engine()
    _engine_activate()


def import_engine(check: bool = True):
    """Import yt-dlp; if an updated copy can't load, fall back to the built-in one."""
    if check:
        use_latest_engine()
    try:
        import yt_dlp as y
        from yt_dlp.utils import download_range_func as d, DownloadCancelled as c
        return y, d, c
    except Exception as e:
        print(f"  (Updated engine failed to load: {e}. Using the built-in engine.)", flush=True)
        sys.path[:] = [p for p in sys.path if not p.startswith(str(ENGINE_DIR))]
        for k in [k for k in sys.modules if k.split(".")[0] in ("yt_dlp", "yt_dlp_ejs")]:
            del sys.modules[k]
        import yt_dlp as y
        from yt_dlp.utils import download_range_func as d, DownloadCancelled as c
        return y, d, c


def deno_path():
    """The JavaScript engine yt-dlp needs for YouTube (bundled in the .exe, or from pip)."""
    for cand in (BUNDLE / "deno.exe", BUNDLE / "deno"):
        if FROZEN and cand.exists():
            return str(cand)
    try:
        import deno
        return deno.find_deno_bin()
    except Exception:
        return shutil.which("deno")


from flask import Flask, jsonify, request, send_file, Response
import downloader as dl
yt_dlp, download_range_func, DownloadCancelled = import_engine()
_ENGINE_START = time.time()


def swap_engine(allow_job: dict | None = None) -> bool:
    """Switch to a newer engine that's already on disk, while no video download is using the old one."""
    global yt_dlp, download_range_func, DownloadCancelled
    busy = [j for j in JOBS.values() if j.get("kind") != "file" and j["status"] in RUNNING_STATES and j is not allow_job]
    if busy:
        return False
    old = getattr(getattr(yt_dlp, "version", None), "__version__", "?")
    try:
        _engine_activate()
        for k in [k for k in sys.modules if k.split(".")[0] in ("yt_dlp", "yt_dlp_ejs")]:
            del sys.modules[k]
        yt_dlp, download_range_func, DownloadCancelled = import_engine(check=False)
        _ENGINE["pending"] = None
        activity("engine switched", old=old, new=yt_dlp.version.__version__)
        return True
    except Exception as e:
        activity("engine switch failed", error=str(e)[:200])
        return False


def engine_watch():
    """While UDM runs (it can stay in the tray for days): look for a newer engine every 3 hours and switch
    to it as soon as no video is downloading."""
    _ENGINE["checked"] = _ENGINE_START
    time.sleep(60)
    while True:
        try:
            new = fetch_latest_engine(force=time.time() - _ENGINE["checked"] > 3 * 3600)
            _ENGINE["checked"] = time.time()
            if new and new != yt_dlp.version.__version__:
                _ENGINE["pending"] = new
            if _ENGINE["pending"]:
                swap_engine()
        except Exception as e:
            activity("engine watch error", error=str(e)[:200])
        time.sleep(600 if _ENGINE["pending"] else 3 * 3600)


ENGINE_PROBLEM = re.compile(r"unable to extract|failed to extract|nsig|signature|player response|requested format is not "
                            r"available|no video formats|http error 403|please update|update yt-dlp|is not a valid url", re.I)

APP_PORT = 5757  # fixed port the browser extension talks to (5000 clashes with macOS AirPlay)
APP_VERSION = "1.1.6-beta"
VERSION_LABEL = "1.1.6 Beta"
PHONE_PORT = 5758  # used only when "Phone access" is switched on
HERE = BUNDLE
DATA_DIR = Path.home() / ".udm"
SETTINGS_FILE = DATA_DIR / "settings.json"
HISTORY_FILE = DATA_DIR / "history.json"
DEFAULT_DIR = Path.home() / "Downloads" / "UDM"
# UDM was earlier called VDM and before that VideoGrab: bring over settings and download history once
for _OLD in (Path.home() / ".vdm", Path.home() / ".videograb"):
    if not DATA_DIR.exists() and _OLD.exists():
        try:
            DATA_DIR.mkdir(parents=True)
            for _n in ("settings.json", "history.json"):
                if (_OLD / _n).exists():
                    shutil.copy2(_OLD / _n, DATA_DIR / _n)
        except Exception:
            pass
DATA_DIR.mkdir(parents=True, exist_ok=True)

app = Flask(__name__)
JOBS: dict[str, dict] = {}
LOCK = threading.Lock()


# ---------------- settings & history ----------------
def load_json(path: Path, default):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return default


def save_json(path: Path, data):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=1, ensure_ascii=False), encoding="utf-8")
    tmp.replace(path)


def get_settings() -> dict:
    s = load_json(SETTINGS_FILE, {})
    s.setdefault("download_dir", str(DEFAULT_DIR))
    s.setdefault("max_concurrent", 3)          # downloads running at the same time (the rest wait in the queue)
    s.setdefault("connections", 8)             # connections per file (IDM-style acceleration)
    s.setdefault("speed_limit_kbps", 0)        # 0 = no limit
    s.setdefault("resume_on_start", True)      # continue downloads that were running when UDM closed
    s.setdefault("auto_update_check", True)    # look for a new UDM version (once a day)
    s.setdefault("close_to_tray", True)        # desktop app: closing the window keeps UDM downloading
    s.setdefault("start_at_login", False)      # desktop app: start UDM (in the tray) when you log in
    s.setdefault("notify", True)               # desktop app: notifications when downloads start / finish
    s.setdefault("ask_save", True)             # desktop app: "Save as" window before browser downloads start
    s.setdefault("show_complete", True)        # desktop app: "Download complete" window
    s.setdefault("category_folders", {})       # a folder per category (Video, Music, Documents ...), optional
    s.setdefault("category_subfolders", True)  # save into <download folder>/<Category>, made when needed
    return s


def download_dir() -> Path:
    d = Path(get_settings()["download_dir"]).expanduser()
    try:
        d.mkdir(parents=True, exist_ok=True)
    except Exception:
        d = DEFAULT_DIR
        d.mkdir(parents=True, exist_ok=True)
    return d


# The desktop app (desktop.py) plugs in here: show the window, native notifications, start at login.
DESKTOP: dict = {"active": False, "tray": False, "show": None, "notify": None, "set_login": None, "quit": None,
                 "install_update": None,
                 "ask_save": None,      # desktop app: "Save as" window before a download from the browser starts
                 "completed": None}     # desktop app: "Download complete" window


def desktop_notify(title: str, body: str):
    if DESKTOP["active"] and DESKTOP["notify"] and get_settings().get("notify", True):
        try:
            DESKTOP["notify"](title, body)
        except Exception:
            pass


HISTORY: list[dict] = load_json(HISTORY_FILE, [])
for _h in HISTORY:   # downloads that were running when UDM was closed (or crashed) get resumed
    if _h.get("status") not in ("done", "error", "cancelled", "paused"):
        _h["status"] = "paused"
        _h["resume_next"] = True


def announce_done(job: dict) -> None:
    """Desktop app: the "Download complete" window. A playlist / board says it once, when all its items are done."""
    if not (DESKTOP["active"] and DESKTOP["completed"]) or not get_settings().get("show_complete", True):
        return
    try:
        lt = job.get("list_title")
        if lt:
            group = [j for j in JOBS.values() if j.get("list_title") == lt and j.get("folder") == job.get("folder")]
            if any(j["status"] not in ("done", "error", "cancelled") for j in group if j is not job):
                return
            DESKTOP["completed"]({"batch": lt, "count": sum(1 for j in group if j["status"] == "done"),
                                  "failed": sum(1 for j in group if j["status"] == "error"), "folder": job.get("folder"),
                                  "id": job["id"]})
        else:
            DESKTOP["completed"](public(job))
    except Exception as e:
        activity("complete window failed", error=str(e)[:200])


def remember(job: dict):
    """Store a finished job in the persistent history (newest first, max 200)."""
    keep = {k: job.get(k) for k in ("id", "url", "title", "platform", "mode", "status", "file", "files",
                                    "error", "warning", "ts", "trim", "folder", "thumbnail", "size",
                                    "source", "request", "done_ts", "kind", "category", "part",
                                    "resumable", "downloaded", "custom_name", "queued_ts", "percent",
                                    "resume_next", "needs_refresh")}
    if job.get("status") in ("done", "error", "cancelled") and not job.get("_logged"):
        job["_logged"] = True
        activity("download " + job["status"], job=job["id"], kind=job.get("kind") or "video", file=job.get("file"),
                 size=job.get("size"), error=(job.get("error") or "").split("\n")[0][:200] or None, url=job.get("url"))
        if job["status"] == "done":
            announce_done(job)
    if job.get("status") in ("done", "error") and not job.get("_notified") and (job.get("source") or "app") in ("app", "phone"):
        job["_notified"] = True
        name = Path(job["file"]).name if job.get("file") else (job.get("title") or job.get("url"))
        if job["status"] == "done":
            desktop_notify("✅ Download finished", name)
        else:
            desktop_notify("⚠️ Download needs attention" if job.get("needs_refresh") else "⚠️ Download failed",
                           f"{name} – " + (job.get("error") or "").split("\n")[0][:120])
    keep["part"] = job.get("_part") or job.get("part")
    if keep.get("request"):     # never store browser cookies on disk
        keep["request"] = {k: v for k, v in keep["request"].items() if k not in ("headers",)}
    with LOCK:
        HISTORY[:] = [h for h in HISTORY if h.get("id") != job["id"]]
        HISTORY.insert(0, keep)
        del HISTORY[200:]
        save_json(HISTORY_FILE, HISTORY)


# ---------------- helpers ----------------
def ffmpeg_path():
    """Use system ffmpeg if installed, otherwise the bundled one from imageio-ffmpeg."""
    found = shutil.which("ffmpeg")
    if found:
        return found
    for cand in ("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg"):
        if Path(cand).exists():
            return cand
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        return None


def detect_platform(url: str) -> str:
    u = url.lower()
    if "youtube.com" in u or "youtu.be" in u:
        return "YouTube"
    if "instagram.com" in u:
        return "Instagram"
    if "pinterest." in u or "pin.it" in u:
        return "Pinterest"
    return "Other"


def parse_time(value) -> float | None:
    """'90', '1:30', '01:02:03', '1m30s', '1h2m', '75.5' -> seconds. Empty -> None."""
    if value is None:
        return None
    v = str(value).strip().lower()
    if not v:
        return None
    if re.fullmatch(r"\d+(\.\d+)?", v):
        return float(v)
    if re.fullmatch(r"\d+(:\d{1,2}){1,2}(\.\d+)?", v):
        parts = [float(p) for p in v.split(":")]
        secs = 0.0
        for p in parts:
            secs = secs * 60 + p
        return secs
    m = re.fullmatch(r"(?:(\d+)h)?\s*(?:(\d+)m)?\s*(?:(\d+(?:\.\d+)?)s)?", v)
    if m and any(m.groups()):
        h, mi, s = (float(x) if x else 0 for x in m.groups())
        return h * 3600 + mi * 60 + s
    raise ValueError(f"Can't read the time “{value}”. Use e.g. 1:30 or 0:01:30")


def fmt_time(s: float) -> str:
    s = int(round(s))
    h, m, x = s // 3600, s % 3600 // 60, s % 60
    return f"{h}h{m:02d}m{x:02d}s" if h else f"{m}m{x:02d}s"


def safe_name(name: str) -> str:
    name = re.sub(r'[\\/:*?"<>|\x00-\x1f]', "_", name).strip(" .")
    return name[:120]


def base_opts(cookies_browser: str | None):
    opts = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "ffmpeg_location": ffmpeg_path(),
        "windowsfilenames": True,
        "noprogress": True,
    }
    dp = deno_path()
    if dp:
        opts["js_runtimes"] = {"deno": {"path": dp}}
    if cookies_browser and cookies_browser != "none":
        # lets Instagram / age-restricted videos work using your browser login
        opts["cookiesfrombrowser"] = (cookies_browser,)
    return opts


def format_selector(mode: str, quality: str) -> str:
    if mode == "audio":
        return "bestaudio[acodec^=mp4a]/bestaudio/best"
    if quality in (None, "", "best"):
        return "bv*+ba/b"
    h = int(quality)
    return f"bv*[height<={h}]+ba/b[height<={h}]/bv*+ba/b"


def format_sort(quality):
    """Prefer H.264 video + AAC audio (plays in QuickTime/Preview).
    For 1440p/4K, YouTube has no H.264, so prefer resolution and convert afterwards."""
    q = str(quality or "best").rstrip("p")
    if q.isdigit() and int(q) > 1080:
        return [f"res:{q}", "vcodec:h264", "acodec:aac"]
    return ["vcodec:h264", f"res:{q}" if q.isdigit() else "res", "acodec:aac"]


def probe_codecs(path, ffmpeg):
    """Return (video_codec, audio_codec) using 'ffmpeg -i' (no ffprobe needed)."""
    r = subprocess.run([ffmpeg, "-hide_banner", "-i", str(path)], capture_output=True, text=True,
                       errors="ignore", **NO_WINDOW)
    v = re.search(r"Stream #.*?Video: (\w+)", r.stderr)
    a = re.search(r"Stream #.*?Audio: (\w+)", r.stderr)
    return (v.group(1).lower() if v else None, a.group(1).lower() if a else None)


def media_duration(path, ffmpeg):
    """Length in seconds of an audio/video file (None if it has no playable media)."""
    r = subprocess.run([ffmpeg, "-hide_banner", "-i", str(path)], capture_output=True, text=True, errors="ignore", **NO_WINDOW)
    m = re.search(r"Duration: (\d+):(\d+):([\d.]+)", r.stderr)
    return int(m[1]) * 3600 + int(m[2]) * 60 + float(m[3]) if m else None


def make_mac_compatible(path, ffmpeg):
    """Re-encode a downloaded video so QuickTime / Preview can play it.
    Returns the final path (same name, .mp4). Does nothing if already compatible."""
    path = Path(path)
    if not ffmpeg or not path.exists() or path.suffix.lower() not in (".mp4", ".mkv", ".webm", ".mov"):
        return path
    vcodec, acodec = probe_codecs(path, ffmpeg)
    if vcodec is None:
        return path
    v_ok = vcodec in ("h264", "hevc")
    a_ok = acodec in (None, "aac", "mp3", "alac")
    if v_ok and a_ok and path.suffix.lower() == ".mp4" and vcodec == "h264":
        return path
    out = path.with_name(path.stem + ".mac-tmp.mp4")
    cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(path), "-map", "0:v:0", "-map", "0:a:0?"]
    if vcodec == "h264":
        cmd += ["-c:v", "copy"]
    elif vcodec == "hevc":
        cmd += ["-c:v", "copy", "-tag:v", "hvc1"]  # QuickTime needs the hvc1 tag
    else:  # vp9 / av1 / others -> H.264
        cmd += ["-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p"]
    cmd += ["-c:a", "copy"] if a_ok else ["-c:a", "aac", "-b:a", "192k"]
    cmd += ["-movflags", "+faststart", str(out)]
    r = subprocess.run(cmd, capture_output=True, text=True, errors="ignore", **NO_WINDOW)
    if r.returncode != 0 or not out.exists():
        out.unlink(missing_ok=True)
        raise RuntimeError("Converting for QuickTime failed: " + r.stderr[-500:])
    final = path.with_suffix(".mp4")
    path.unlink(missing_ok=True)
    out.replace(final)
    return final


def clean_error(e) -> str:
    msg = re.sub(r"\x1b\[[0-9;]*m", "", str(e)).replace("ERROR: ", "")
    msg = re.sub(r"\s*\(caused by <[^>]*>\)", "", msg)          # drop Python's technical tail
    low = msg.lower()
    site = (re.match(r"\[?(\w+)\]?:?", msg) or [None, None])[1]
    if "http error 412" in low or "http error 429" in low or "too many requests" in low:
        return (f"{site or 'The site'} turned the request away (it limits some networks and fast repeated requests). "
                "Wait a little and try again; if it keeps happening, set 'Login from' to your browser.")
    if any(k in low for k in ("login", "cookies", "private", "rate-limit", "sign in", "confirm you")):
        msg += ("\n\nTip: choose your browser under 'Login from' "
                "(and make sure you're logged in to the site in that browser).")
    elif "drm" in low:
        msg = ("This video is protected with DRM (copy protection), so it can't be downloaded. "
               "This is common on Netflix, Prime Video, Hotstar, Disney+ and similar paid services.")
    elif "403" in low and "forbidden" in low:
        msg += ("\n\nTip: the site refused the download. If this came from a stream found on a web page, "
                "download it from the extension while that page is open, or set 'Login from' to your browser.")
    elif "unsupported url" in low:
        msg += "\n\nTip: check the link is a direct link to a video, reel, post or pin."
    return msg


# ---------------- the download job ----------------
CATEGORIES = ("Video", "Music", "Documents", "Compressed", "Programs", "Images", "Other")


def category_folder(cat: str) -> Path:
    """The folder for a category: the one set for it (Save window "Always save … here"), else a folder named
    after it inside the download folder (Downloads/UDM/Video, …/Music, …) - unless switched off in Options."""
    s = get_settings()
    cf = (s.get("category_folders") or {}).get(cat)
    if cf:
        return Path(cf).expanduser()
    if cat in CATEGORIES and s.get("category_subfolders", True):
        return download_dir() / cat
    return download_dir()


def job_category(data: dict) -> str:
    return data.get("category") or ("Music" if data.get("mode") == "audio" else ("Video" if data.get("kind") != "file" else "Other"))


def job_folder(data: dict) -> str:
    """Where a new download goes: the folder chosen for it, else its category's folder."""
    if data.get("folder"):
        return str(Path(data["folder"]).expanduser())
    return str(category_folder(job_category(data)))


ASK_SOURCES_SKIP = ("app", "phone", "list")


def start_or_ask(job: dict, data: dict) -> None:
    """Downloads handed over by the browser add-on: in the desktop app, first show the "Save as" window
    (folder, name, category, Start download) - unless switched off in Options. Everything else starts now."""
    src = data.get("source") or job.get("source") or "app"
    if DESKTOP["active"] and DESKTOP["ask_save"] and src not in ASK_SOURCES_SKIP and get_settings().get("ask_save", True):
        job["_data"] = data
        job["status"] = "asking"
        activity("asking where to save", job=job["id"], source=src, kind=job.get("kind"), url=job.get("url"))
        try:
            DESKTOP["ask_save"](public(job))
            return
        except Exception as e:
            activity("save window failed", error=str(e)[:200])
    activity("download queued", job=job["id"], source=src, kind=job.get("kind") or "video", url=job.get("url"),
             folder=job.get("folder"))
    enqueue(job, data)


def new_job(data: dict) -> dict:
    url = data["url"]
    job = {
        "id": uuid.uuid4().hex[:10], "url": url, "platform": detect_platform(url),
        "title": data.get("title") or "", "mode": data.get("mode", "video"),
        "status": "queued", "percent": 0, "speed": "", "eta": "", "file": None, "files": [],
        "error": None, "warning": None, "ts": time.time(), "cancel": False, "trim": None,
        "folder": job_folder(data), "thumbnail": data.get("thumbnail") or None, "size": None,
        "source": data.get("source") or "app",
        "request": {k: v for k, v in data.items() if k not in ("source",)},
        "kind": data.get("kind") or "video",
        "category": job_category(data),
        "queued_ts": time.time(),
    }
    if not data.get("folder") and job["kind"] == "file":
        # the real file name (so its category) is often only known once the download starts:
        # the downloader then moves it to the right category folder before writing anything
        job["_cat_folder"] = category_folder
    JOBS[job["id"]] = job
    return job


def drop_repeated_id(f: Path) -> Path:
    """'video [video].mp4' -> 'video.mp4': for plain links the 'id' is just the name again."""
    m = re.match(r"^(.+?) \[(.+?)\](.*)$", f.stem)
    if not m or m[1].strip().lower() != m[2].strip().lower():
        return f
    new = f.with_name(m[1] + m[3] + f.suffix)
    if new.exists():
        return f
    try:
        f.rename(new)
        return new
    except OSError:
        return f


def build_opts(job: dict, data: dict, finals: list, extras: bool = True) -> dict:
    mode = data.get("mode", "video")
    quality = str(data.get("quality", "best")).rstrip("p") or "best"
    audio_fmt = data.get("audio_format", "mp3")
    mac_compat = data.get("mac_compat", True)
    folder = Path(job["folder"])

    def hook(d):
        if job["cancel"] or job.get("_pause"):
            raise DownloadCancelled("Cancelled")
        for k in ("tmpfilename", "filename"):
            if d.get(k):
                job.setdefault("_tmp", set()).add(d[k])
        inf = d.get("info_dict") or {}
        if inf:
            if not job["title"] and inf.get("title") and not re.fullmatch(r"(master|index|playlist|manifest)", inf["title"]):
                job["title"] = inf["title"]
            if not job.get("thumbnail") and inf.get("thumbnail"):
                job["thumbnail"] = inf["thumbnail"]
        if d.get("total_bytes") or d.get("total_bytes_estimate"):
            job["size"] = d.get("total_bytes") or d.get("total_bytes_estimate")
        if d["status"] == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            done = d.get("downloaded_bytes", 0)
            pct = round(done * 100 / total, 1) if total else None
            job.update(status="downloading", percent=pct if pct is not None else job["percent"],
                       speed=(d.get("_speed_str") or "").strip(), eta=(d.get("_eta_str") or "").strip(),
                       indeterminate=pct is None)
        elif d["status"] == "finished":
            job.update(status="processing", percent=100)

    # ---- file name ----
    custom = safe_name(data.get("filename") or "")
    stem = custom or "%(title).80s [%(id)s]"
    if data.get("all_items"):
        stem += " %(playlist_index|)s"
    if mode == "video" and quality != "best":
        stem += f" [{quality}p]"
    start, end = parse_time(data.get("start")), parse_time(data.get("end"))
    if start is not None or end is not None:
        start = start or 0.0
        if end is not None and end <= start:
            raise ValueError("The end time must be after the start time.")
        job["trim"] = f"{fmt_time(start)}–{fmt_time(end) if end is not None else 'end'}"
        job["_cut"] = f" (cut {fmt_time(start)}-{fmt_time(end) if end is not None else 'end'})"
        stem += job["_cut"]

    if mode == "audio":
        # Separate working name, so making an MP3 never overwrites or deletes a video with the same name
        stem += AUDIO_TAG
    opts = base_opts(data.get("cookies"))
    lim = int(get_settings().get("speed_limit_kbps") or 0)
    if lim:
        opts["ratelimit"] = lim * 1024
    referer = (data.get("referer") or "").strip()
    if referer.startswith("http"):
        # streams found on a web page usually only play when they're asked for "from" that page
        from urllib.parse import urlsplit
        o = urlsplit(referer)
        opts["http_headers"] = {"Referer": referer, "Origin": f"{o.scheme}://{o.netloc}"}
    opts.update({
        "format": format_selector(mode, quality),
        "format_sort": format_sort(quality) if (mac_compat and mode == "video") else [],
        "outtmpl": {"default": str(folder / f"{stem}.%(ext)s"),
                    "thumbnail": str(folder / f"{stem}.%(ext)s"),
                    "subtitle": str(folder / f"{stem}.%(ext)s")},
        "progress_hooks": [hook],
        "post_hooks": [lambda fp: finals.append(fp)],
        "noplaylist": not data.get("all_items", False),
        "postprocessors": [],
    })

    # ---- trim: only download the chosen part ----
    if start is not None:
        opts["download_ranges"] = download_range_func(None, [(start, end if end is not None else float("inf"))])
        opts["force_keyframes_at_cuts"] = bool(data.get("precise", True))

    pps = opts["postprocessors"]
    if mode == "audio":
        pps.append({"key": "FFmpegExtractAudio", "preferredcodec": audio_fmt, "preferredquality": "192"})
        pps.append({"key": "FFmpegMetadata", "add_metadata": True})   # title / artist tags
    else:
        opts["merge_output_format"] = "mp4"

    if extras:
        # ---- subtitles as .srt files next to the video ----
        subs = data.get("subtitles", "off")
        if subs and subs != "off" and mode == "video":
            opts.update({"writesubtitles": True, "writeautomaticsub": True,
                         "subtitleslangs": ["en.*", "en"] if subs == "en" else ["all", "-live_chat"],
                         "subtitlesformat": "srt/vtt/best"})
            if subs != "en":
                opts["writeautomaticsub"] = False   # 'all' auto-translations would be 100+ files
            pps.append({"key": "FFmpegSubtitlesConvertor", "format": "srt", "when": "before_dl"})
        # ---- cover image ----
        cover = bool(data.get("save_thumbnail"))
        embed = mode == "audio" and audio_fmt in ("mp3", "m4a") and data.get("embed_cover", True)
        if cover or embed:
            opts["writethumbnail"] = True
            pps.append({"key": "FFmpegThumbnailsConvertor", "format": "jpg", "when": "before_dl"})
        if embed:
            pps.append({"key": "EmbedThumbnail", "already_have_thumbnail": cover})
    return opts


AUDIO_TAG = ".vg-audio"


def unique_path(p: Path) -> Path:
    if not p.exists():
        return p
    for i in range(2, 1000):
        cand = p.with_name(f"{p.stem} ({i}){p.suffix}")
        if not cand.exists():
            return cand
    return p


def finish_audio_names(files: list[Path]) -> list[Path]:
    """'Song.vg-audio.mp3' -> 'Song.mp3' (and its cover image), without overwriting anything."""
    out = []
    for f in files:
        if AUDIO_TAG in f.name:
            for sib in f.parent.glob(f.name.split(AUDIO_TAG)[0].replace("[", "[[]") + AUDIO_TAG + ".*"):
                if sib != f and sib.suffix.lower() in (".jpg", ".png", ".webp"):
                    sib.replace(unique_path(sib.with_name(sib.name.replace(AUDIO_TAG, ""))))
            target = unique_path(f.with_name(f.name.replace(AUDIO_TAG, "")))
            f.replace(target)
            f = target
        out.append(f)
    return out


def cleanup_leftovers(job: dict):
    """Remove half-finished and temporary files after a cancelled or failed download."""
    for t in job.get("_tmp", ()):
        tp = Path(t)
        base = Path(t[:-5]) if t.endswith(".part") else tp
        for p in (tp, Path(t + ".ytdl"), Path(str(base) + ".part"), Path(str(base) + ".ytdl"), base):
            try:
                # .part/.ytdl are always scraps; a finished file is only removed if it's our audio working copy
                if p.exists() and (p.suffix in (".part", ".ytdl") or AUDIO_TAG in p.name):
                    p.unlink()
            except Exception:
                pass
    # a failed trim can leave an empty piece that never reported its name
    cut = job.get("_cut")
    if cut:
        try:
            for p in Path(job["folder"]).glob("*.part"):
                if cut in p.name and p.stat().st_size == 0 and p.stat().st_mtime >= job["ts"] - 1:
                    p.unlink()
        except Exception:
            pass


LINKEDIN = re.compile(r"https?://(?:[\w-]+\.)?(?:linkedin\.com|lnkd\.in)/", re.I)


def linkedin_video(url: str) -> dict | None:
    """Second try for LinkedIn posts the engine can't read (sign-in wall, other link formats, lnkd.in short links):
    LinkedIn's public embed page of the post shows the video. Returns {title, thumbnail, url, sources} or None."""
    import html as _html
    import urllib.request
    try:
        ua = {"User-Agent": dl.DEFAULT_UA}
        if "lnkd.in/" in url:          # short link: follow it to the post
            with urllib.request.urlopen(urllib.request.Request(url, headers=ua), timeout=15, context=udm_ssl()) as r:
                url = r.geturl()
        m = re.search(r"urn:li:(activity|ugcPost|share):(\d+)", url) or re.search(r"-(activity|ugcPost|share)-(\d+)-", url)
        if not m:
            return None
        kinds = [m[1]] + [k for k in ("activity", "ugcPost", "share") if k != m[1]]
        for k in kinds:
            emb = f"https://www.linkedin.com/embed/feed/update/urn:li:{k}:{m[2]}"
            try:
                with urllib.request.urlopen(urllib.request.Request(emb, headers=ua), timeout=20, context=udm_ssl()) as r:
                    page = r.read().decode("utf-8", "replace")
            except Exception:
                continue
            v = re.search(r'<video[^>]+data-sources="([^"]+)"', page)
            if not v:
                continue
            srcs = sorted(json.loads(_html.unescape(v[1])), key=lambda x: float(x.get("data-bitrate") or 0), reverse=True)
            title = re.search(r"<title>([^<]*)</title>", page)
            poster = re.search(r'data-poster-url="([^"]+)"', page)
            if srcs and srcs[0].get("src"):
                activity("linkedin fallback", post=f"{k}:{m[2]}", sources=len(srcs))
                return {"title": _html.unescape(title[1]).strip() if title else f"LinkedIn video {m[2]}",
                        "thumbnail": _html.unescape(poster[1]) if poster else None,
                        "url": _html.unescape(srcs[0]["src"]), "sources": srcs}
    except Exception as e:
        activity("linkedin fallback failed", error=str(e)[:200])
    return None


def udm_ssl():
    import udm_update
    return udm_update.ssl_context()


def run_job(job: dict, data: dict):
    mode = job["mode"]
    mac_compat = data.get("mac_compat", True)
    attempt_extras = True
    while True:
        finals: list[str] = []
        try:
            opts = build_opts(job, data, finals, extras=attempt_extras)
            job["status"] = "starting"
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(job["url"], download=True)
            entries = [e for e in (info.get("entries") or []) if e] if info.get("entries") is not None else [info]
            if not job["title"]:
                job["title"] = info.get("title") or (entries[0].get("title") if entries else "") or ""
            files = [Path(f) for f in dict.fromkeys(finals) if Path(f).exists()]
            if not files:  # e.g. "already downloaded" – find it on disk
                for e in entries:
                    for key in ("filepath", "_filename"):
                        p = e.get("requested_downloads", [{}])[0].get(key) if e.get("requested_downloads") else e.get(key)
                        if p and Path(p).exists():
                            files.append(Path(p))
                            break
            # make sure we really got something playable (e.g. a trim past the end gives an empty file)
            ff = ffmpeg_path()
            media_ext = (".mp4", ".mkv", ".webm", ".mov", ".mp3", ".m4a", ".wav", ".opus", ".ogg")
            empty = [f for f in files if f.suffix.lower() in media_ext and ff and not (media_duration(f, ff) or 0) > 0]
            if empty:
                for f in empty:
                    f.unlink(missing_ok=True)
                files = [f for f in files if f not in empty]
                if not files:
                    raise RuntimeError("ffmpeg exited: empty result" if job.get("trim") else
                                       "The download finished but the file was empty. Please try again.")
            if mode == "audio":
                files = finish_audio_names(files)
            if mode == "video" and mac_compat:
                job["status"] = "converting"
                files = [make_mac_compatible(f, ffmpeg_path()) if f.suffix.lower() in (".mp4", ".mkv", ".webm", ".mov") else f
                         for f in files]
            files = [drop_repeated_id(f) for f in files]
            job.update(status="done", percent=100, files=[str(f) for f in files],
                       file=str(files[0]) if files else None, done_ts=time.time(),
                       size=sum(f.stat().st_size for f in files if f.exists()) or job.get("size"))
            break
        except DownloadCancelled:
            if job.get("_pause") and not job["cancel"]:
                job.update(status="paused", speed="", eta="")     # keep the .part file: yt-dlp continues it
                job["_pause"] = False
                remember(job)
                return
            cleanup_leftovers(job)
            job.update(status="cancelled", error="Cancelled")
            break
        except Exception as e:
            msg = str(e).lower()
            # subtitle / cover image problems shouldn't cost you the video: retry without them
            if attempt_extras and any(k in msg for k in ("subtitle", "thumbnail", "embedthumbnail")):
                attempt_extras = False
                job["warning"] = "Subtitles or the cover image weren't available, so the video was saved without them."
                continue
            # LinkedIn post the engine couldn't read: take the video from the post's public embed page
            if LINKEDIN.match(job["url"]) and not job.get("_li_retry"):
                job["_li_retry"] = True
                li = linkedin_video(job["url"])
                if li:
                    job["url"] = li["url"]
                    job["title"] = job.get("title") or li["title"]
                    continue
            # a site changed and the engine can't read it: get the newest engine now and try once more
            if FROZEN and not job.get("_engine_retry") and ENGINE_PROBLEM.search(msg):
                job["_engine_retry"] = True
                new = fetch_latest_engine(force=True)
                if new and swap_engine(allow_job=job):
                    activity("download retried with newer engine", job=job["id"], engine=new, url=job["url"])
                    continue
            cleanup_leftovers(job)
            if job.get("trim") and ("ffmpeg exited" in msg or "postprocessing" in msg):
                job.update(status="error", error=f"Couldn't cut {job['trim']}. Check the trim times - "
                                                  "the start may be after the end of the video.")
            else:
                job.update(status="error", error=clean_error(e))
            break
    job["cancel"] = False
    remember(job)


def human_size(b) -> str:
    b = float(b or 0)
    for u in ("B", "KB", "MB", "GB"):
        if b < 1024 or u == "GB":
            return f"{b:.0f} {u}" if u in ("B", "KB") else f"{b:.1f} {u}"
        b /= 1024
    return ""


def fmt_eta(s) -> str:
    if s is None:
        return ""
    s = int(s)
    return f"{s // 3600}:{s % 3600 // 60:02d}:{s % 60:02d}" if s >= 3600 else f"{s // 60:02d}:{s % 60:02d}"


# ---------------- queue (like IDM: only N downloads run at once, the rest wait) ----------------
RUNNING_STATES = ("starting", "connecting", "downloading", "processing", "converting", "cancelling")
QLOCK = threading.Lock()


def pump():
    """Start waiting downloads while there are free slots."""
    with QLOCK:
        limit = max(1, int(get_settings().get("max_concurrent") or 3))
        running = sum(1 for j in JOBS.values() if j["status"] in RUNNING_STATES)
        waiting = sorted((j for j in JOBS.values() if j["status"] == "queued"), key=lambda j: j.get("queued_ts", 0))
        for j in waiting[:max(0, limit - running)]:
            j["status"] = "starting"
            target = run_file_job if j.get("kind") == "file" else run_job_then_pump
            threading.Thread(target=target, args=(j, j["_data"]), daemon=True).start()


def enqueue(job: dict, data: dict):
    job["_data"] = data
    job["status"] = "queued"
    job["queued_ts"] = time.time()
    job["cancel"] = False
    job["_pause"] = False
    pump()


def run_job_then_pump(job, data):
    try:
        run_job(job, data)
    finally:
        pump()


def run_file_job(job: dict, data: dict):
    """Any file (zip, pdf, exe, ...) with several connections at once."""
    s = get_settings()
    dl.LIMITER.rate = int(s.get("speed_limit_kbps") or 0) * 1024
    headers = dict(data.get("headers") or {})
    ua = headers.pop("user_agent", None)
    if ua:
        headers["User-Agent"] = ua
    if data.get("referer"):
        headers["Referer"] = data["referer"]
    try:
        remember(job)
        dl.run_file_download(job, headers, Path(job["folder"]), int(data.get("connections") or s.get("connections") or 8),
                             unique_path)
        job.update(status="done", done_ts=time.time(), error=None, awaiting_refresh=False, needs_refresh=False)
    except InterruptedError as e:
        if str(e) == "paused":
            job.update(status="paused")
            job["_pause"] = False
        else:
            job.update(status="cancelled", error="Cancelled")
    except dl.LinkExpired as e:
        has_progress = bool(job.get("_part") and Path(job["_part"]).exists() and (job.get("downloaded") or 0) > 0)
        job.update(status="error", needs_refresh=True, resumable=True,
                   error=f"{e}. Use 'Refresh download address' to continue from where it stopped"
                         + (f" ({human_size(job.get('downloaded'))} already downloaded)." if has_progress else "."))
    except Exception as e:
        msg = str(e)
        if "403" in msg or "401" in msg:
            msg += ("\nThe site refused the download. Start it from the browser with the UDM add-on, "
                    "so your login is passed along.")
        job.update(status="error", error=msg, resumable=bool(job.get("_part")))
    finally:
        job["cancel"] = False
        remember(job)
        pump()


def public(job: dict) -> dict:
    out = {k: v for k, v in job.items() if k != "cancel" and not k.startswith("_")}
    out["filename"] = Path(job["file"]).name if job.get("file") else (job.get("filename_planned") or None)
    if job.get("speed_bps") is not None and job.get("status") == "downloading":
        out["speed"] = human_size(job["speed_bps"]) + "/s" if job["speed_bps"] else ""
        out["eta"] = fmt_eta(job.get("eta_s"))
    out["exists"] = bool(job.get("file") and Path(job["file"]).exists())
    return out


# ---------------- pages ----------------
def page_html(name: str) -> str:
    """The web pages (phone page; browser version). The desktop app has them built into its compiled code."""
    try:
        import udm_embedded              # created by the build: pages inside the compiled app
        if name in udm_embedded.PAGES:
            return udm_embedded.PAGES[name]
    except ImportError:
        pass
    return (HERE / name).read_text(encoding="utf-8")


# ---------------- security ----------------
# The computer itself (127.0.0.1) can use everything. Browser extensions may call the API.
# Phones on your Wi-Fi only get in when "Phone access" is on AND they know the secret key from the QR code.
ALLOWED_ORIGIN_PREFIXES = ("chrome-extension://", "moz-extension://", "safari-web-extension://",
                           "extension://")
LOCAL_HOSTS = {f"127.0.0.1:{APP_PORT}", f"localhost:{APP_PORT}", f"127.0.0.1:{PHONE_PORT}", f"localhost:{PHONE_PORT}"}
# things a phone must never do on your computer
LOCAL_ONLY = ("/api/update-install", "/api/open-in-browser", "/api/settings", "/api/choose-folder", "/api/open-folder", "/api/open-file", "/api/clear-history",
              "/api/phone", "/api/extension", "/api/reveal-extension", "/api/remove", "/api/delete",
              "/api/pause-all", "/api/resume-all", "/api/open-url", "/api/refresh", "/api/quit",
              "/api/show-window", "/api/notify", "/api/addon-update")


def is_local_request():
    return request.remote_addr in ("127.0.0.1", "::1")


def host_is_ip(host: str) -> bool:
    h = host.rsplit(":", 1)[0].strip("[]")
    try:
        ipaddress.ip_address(h)
        return True
    except ValueError:
        return False


def phone_key_ok() -> bool:
    s = get_settings()
    key = request.args.get("k") or request.cookies.get("vgk") or request.headers.get("X-VideoGrab-Key") or ""
    return bool(s.get("phone_enabled") and s.get("phone_key") and key and secrets.compare_digest(key, s["phone_key"]))


@app.before_request
def guard():
    p = request.path
    local = is_local_request()
    if local:
        # blocks "DNS rebinding" tricks where a website pretends to be 127.0.0.1
        if request.host not in LOCAL_HOSTS and not host_is_ip(request.host):
            return jsonify(error="Forbidden host"), 403
    else:
        if not host_is_ip(request.host) or not phone_key_ok():
            return Response("UDM: phone access is off or this link is old. "
                            "Scan the QR code in UDM on your computer again.", 403, mimetype="text/plain")
        if p.startswith(LOCAL_ONLY):
            return jsonify(error="Not allowed from a phone"), 403
        if p == "/":
            return redirect_to_mobile()
    if not p.startswith("/api/"):
        return None
    origin = request.headers.get("Origin")
    same_origin = origin == f"{request.scheme}://{request.host}"
    if origin and not (same_origin or origin.startswith(ALLOWED_ORIGIN_PREFIXES)):
        return jsonify(error="Forbidden origin"), 403
    if request.method == "OPTIONS":
        return ("", 204)
    # A custom header can't be sent cross-site without a CORS preflight, which websites fail.
    if request.method == "POST" and request.headers.get("X-VideoGrab") != "1":
        return jsonify(error="Missing X-VideoGrab header"), 403
    return None


def redirect_to_mobile():
    from flask import redirect
    return redirect("/m")


@app.after_request
def cors(resp):
    origin = request.headers.get("Origin")
    if origin and origin.startswith(ALLOWED_ORIGIN_PREFIXES):
        resp.headers["Access-Control-Allow-Origin"] = origin
        resp.headers["Access-Control-Allow-Headers"] = "Content-Type, X-VideoGrab"
        resp.headers["Access-Control-Allow-Methods"] = "GET, POST, OPTIONS"
        resp.headers["Vary"] = "Origin"
    # remember the phone key in a cookie so the phone page's links keep working
    if request.args.get("k") and not is_local_request() and phone_key_ok():
        resp.set_cookie("vgk", request.args["k"], max_age=31536000, httponly=True, samesite="Strict")
    return resp


# ---------------- phone access (same Wi-Fi) ----------------
PHONE = {"server": None, "thread": None, "error": None}


def lan_ips() -> list[str]:
    ips = []
    try:
        sk = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sk.connect(("10.255.255.255", 1))          # no data is sent; just picks the Wi-Fi/LAN address
        ips.append(sk.getsockname()[0])
        sk.close()
    except Exception:
        pass
    try:
        for inf in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            if inf[4][0] not in ips:
                ips.append(inf[4][0])
    except Exception:
        pass
    return [i for i in ips if not i.startswith(("127.", "169.254."))]


def start_phone_server() -> str | None:
    if PHONE["server"]:
        return None
    try:
        from werkzeug.serving import make_server
        srv = make_server("0.0.0.0", PHONE_PORT, app, threaded=True)
    except Exception as e:
        PHONE["error"] = f"Couldn't open port {PHONE_PORT}: {e}"
        return PHONE["error"]
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    PHONE.update(server=srv, thread=t, error=None)
    return None


def stop_phone_server():
    srv = PHONE.get("server")
    if srv:
        threading.Thread(target=srv.shutdown, daemon=True).start()
    PHONE.update(server=None, thread=None)


def phone_info() -> dict:
    s = get_settings()
    ips = lan_ips()
    url = f"http://{ips[0]}:{PHONE_PORT}/m?k={s.get('phone_key', '')}" if ips and s.get("phone_key") else None
    svg = None
    if url and s.get("phone_enabled"):
        try:
            import qrcode
            import qrcode.image.svg
            img = qrcode.make(url, image_factory=qrcode.image.svg.SvgPathImage, box_size=10, border=2)
            svg = img.to_string(encoding="unicode")
        except Exception as e:
            print(f"  (QR code couldn't be made: {e})", flush=True)
            svg = None
    return {"enabled": bool(s.get("phone_enabled")), "running": bool(PHONE["server"]), "url": url,
            "other_urls": [f"http://{i}:{PHONE_PORT}/m?k={s.get('phone_key', '')}" for i in ips[1:]],
            "qr_svg": svg, "error": PHONE["error"]}


# ---------------- browser add-on helper ----------------
def addon_home(browser: str) -> Path:
    """The folder the browser loads the manually installed add-on from (kept up to date by UDM)."""
    return Path.home() / "UDM Add-on" / ("Firefox" if browser == "firefox" else "Chrome, Edge, Brave, Opera")


def manifest_version(folder: Path) -> str:
    try:
        return json.loads((folder / "manifest.json").read_text(encoding="utf-8"))["version"]
    except Exception:
        return ""


def extension_dir(browser: str) -> Path:
    name = "extension-firefox" if browser == "firefox" else "extension-chrome"
    src = HERE / name
    if not FROZEN and not addon_home(browser).exists():
        return src
    # In UDM.exe the add-on lives inside the app; copy it somewhere permanent and easy to find,
    # because the browser keeps loading it from that folder.
    dst = addon_home(browser)
    if not FROZEN:
        return dst                       # updated from GitHub with the add-on's Update button
    import udm_update
    if udm_update.is_newer(manifest_version(dst), manifest_version(src)):
        return dst                       # already newer (updated from GitHub): don't put the older copy back
    try:
        def differs(f: Path) -> bool:
            t = dst / f.relative_to(src)
            return not t.exists() or t.stat().st_size != f.stat().st_size or t.read_bytes() != f.read_bytes()
        if any(differs(f) for f in src.rglob("*") if f.is_file()):      # new or changed add-on files
            shutil.rmtree(dst, ignore_errors=True)
            shutil.copytree(src, dst)
        return dst
    except Exception:
        return src


# ---------------- API ----------------
def bundled_addon_version() -> str:
    """Version of the newest add-on files UDM has - in the app, or downloaded from GitHub with the add-on's
    Update button (the add-on reloads itself when they're newer)."""
    import udm_update
    best = manifest_version(BUNDLE / "extension-chrome")
    got = manifest_version(addon_home("chrome"))
    return got if udm_update.is_newer(got, best) else best


# ---------------- add-on updates from GitHub ----------------
ADDON_ASSET = {"chrome": "UDM-addon-chrome-manual.zip", "firefox": "UDM-addon-firefox.zip"}
_ADDON_REL: dict = {"t": 0, "rel": None}


def addon_release(force: bool = False) -> dict:
    """The newest UDM release on GitHub (cached 10 minutes)."""
    import udm_update
    if force or not _ADDON_REL["rel"] or time.time() - _ADDON_REL["t"] > 600:
        with udm_update._get(udm_update.API_URL) as r:
            _ADDON_REL.update(rel=json.load(r), t=time.time())
    return _ADDON_REL["rel"]


def addon_update_info(browser: str, current: str = "", force: bool = False) -> dict:
    import udm_update
    rel = addon_release(force)
    tag = rel.get("tag_name") or ""
    asset = next((a for a in rel.get("assets") or [] if a.get("name") == ADDON_ASSET[browser]), None)
    latest = tag.lstrip("vV").split("-")[0]
    return {"latest": latest, "tag": tag, "current": current, "newer": bool(asset) and udm_update.is_newer(latest, current),
            "asset": {"name": asset["name"], "url": asset["browser_download_url"], "size": asset.get("size") or 0,
                      "digest": asset.get("digest") or ""} if asset else None,
            "folder": str(addon_home(browser)), "url": rel.get("html_url") or udm_update.RELEASES_URL}


def install_addon_update(browser: str, info: dict) -> str:
    """Download the add-on from GitHub (size + SHA-256 checked), check it, and put it in the add-on folder.
    The old files are kept until the new ones are in place, so a failure never leaves a broken add-on."""
    import zipfile
    import udm_update
    zpath = udm_update.download(info["asset"])
    work = zpath.parent / "addon"
    with zipfile.ZipFile(zpath) as z:
        for n in z.namelist():                                  # no "../" tricks
            if n.startswith(("/", "\\")) or ".." in Path(n).parts:
                raise IOError("The add-on download looks wrong - not installing it.")
        z.extractall(work)
    root = work if (work / "manifest.json").exists() else next((d for d in work.iterdir() if (d / "manifest.json").exists()), None)
    if not root:
        raise IOError("The add-on download has no manifest.json - not installing it.")
    m = json.loads((root / "manifest.json").read_text(encoding="utf-8"))
    if "UDM" not in (m.get("name") or "") or not udm_update.is_newer(m.get("version", ""), info.get("current") or "0"):
        raise IOError(f"The downloaded add-on ({m.get('version')}) isn't a newer UDM add-on - not installing it.")
    dst = addon_home(browser)
    dst.parent.mkdir(parents=True, exist_ok=True)
    old = dst.with_name(dst.name + " (old)")
    shutil.rmtree(old, ignore_errors=True)
    if dst.exists():
        dst.rename(old)
    try:
        shutil.copytree(root, dst)
    except Exception:
        shutil.rmtree(dst, ignore_errors=True)
        if old.exists():
            old.rename(dst)
        raise
    shutil.rmtree(old, ignore_errors=True)
    shutil.rmtree(zpath.parent, ignore_errors=True)
    return m["version"]


@app.get("/api/addon-update")
def api_addon_update_check():
    browser = "firefox" if request.args.get("browser") == "firefox" else "chrome"
    try:
        info = addon_update_info(browser, request.args.get("current", ""), force=request.args.get("force") == "1")
    except Exception as e:
        return jsonify(error="Couldn't reach GitHub to look for updates: " + clean_error(str(e))), 502
    info.pop("asset", None)
    return jsonify(info)


@app.post("/api/addon-update")
def api_addon_update():
    """The add-on's Update button: get its newest version from GitHub into the add-on folder, then the add-on
    reloads itself from there - no reinstalling."""
    d = request.get_json(force=True) or {}
    browser = "firefox" if d.get("browser") == "firefox" else "chrome"
    current = str(d.get("current") or "")[:20]
    try:
        info = addon_update_info(browser, current, force=True)
        if not info["newer"]:
            return jsonify(updated=False, latest=info["latest"], folder=info["folder"])
        activity("add-on update", browser=browser, current=current, latest=info["latest"])
        v = install_addon_update(browser, info)
    except Exception as e:
        activity("add-on update failed", browser=browser, error=str(e)[:200])
        return jsonify(error="The add-on update didn't work: " + clean_error(str(e))), 500
    activity("add-on updated", browser=browser, version=v, folder=info["folder"])
    return jsonify(updated=True, version=v, folder=info["folder"])


@app.get("/api/ping")
def api_ping():
    return jsonify(app="UDM", version=APP_VERSION, version_label=VERSION_LABEL, folder=str(download_dir()),
                   engine=yt_dlp.version.__version__, engine_path=str(Path(yt_dlp.__file__).parent),
                   youtube_js=bool(deno_path()), ffmpeg=bool(ffmpeg_path()), packaged=bool(FROZEN),
                   addon_version=bundled_addon_version())


_UPDATE: dict = {"t": 0, "info": None}


def update_check(force: bool = False) -> dict:
    """Is there a newer UDM on GitHub? (cached for 6 hours)"""
    import udm_update
    if force or not _UPDATE["info"] or time.time() - _UPDATE["t"] > 6 * 3600:
        try:
            # UDM_UPDATE_PRETEND: tests pretend to be an older version to exercise the updater
            info = udm_update.check(os.environ.get("UDM_UPDATE_PRETEND") or APP_VERSION)
        except Exception as e:
            why = str(getattr(e, "reason", "") or e)
            plain = ("UDM couldn't reach GitHub to check for updates. Check your internet connection and try again."
                     if not re.search(r"\b(403|rate limit)", why, re.I) else
                     "GitHub is busy right now (too many checks). Try again in an hour.")
            activity("update check failed", error=why[:200])
            return {"error": f"{plain}\n\nDetails: {why}", "current": APP_VERSION}
        ok, why = udm_update.can_self_update()
        # A new release whose file for this computer isn't built yet (it appears a little later):
        # don't offer it and don't send people to a page without their file - wait until it's there.
        pending = bool(info.get("newer") and not info.get("asset") and udm_update.install_location() is not None
                       and udm_update.asset_name())
        what = {"UDM-Windows.zip": "Windows", "UDM-Mac-AppleSilicon.zip": "Mac (Apple chip)",
                "UDM-Mac-Intel.zip": "Mac (Intel)"}.get(udm_update.asset_name() or "", "this computer")
        wait = (f"UDM {udm_update.pretty(info.get('version') or '')} for {what} is still being prepared. "
                "UDM will offer it here as soon as it's ready - usually within a few hours.")
        info.update(current=APP_VERSION, can_update=bool(ok and info.get("asset")), pending=pending,
                    why=wait if pending else (why or ("" if info.get("asset") else
                                                      "This version has no download for this computer.")))
        _UPDATE.update(t=time.time(), info=info)
        activity("update check", newest=info.get("version"), newer=bool(info.get("newer")) or None,
                 file_ready=bool(info.get("asset")) if info.get("newer") else None)
    return _UPDATE["info"]


@app.get("/api/update-check")
def api_update_check():
    return jsonify(update_check(force=request.args.get("force") == "1"))


@app.post("/api/update-install")
def api_update_install():
    """Install the newest version now (desktop app only): same as Help > Check for updates > Update now."""
    info = update_check(force=True)
    if info.get("error") or not info.get("newer"):
        return jsonify(error=info.get("error") or "UDM is up to date"), 400
    if not info.get("can_update") or not DESKTOP["install_update"]:
        return jsonify(error=info.get("why") or "Only the UDM desktop app can update itself"), 400
    DESKTOP["install_update"](info)
    return jsonify(ok=True, version=info["version"])


@app.get("/api/settings")
def api_get_settings():
    return jsonify(get_settings() | {"default_dir": str(DEFAULT_DIR)})


@app.post("/api/settings")
def api_set_settings():
    data = request.get_json(force=True)
    s = get_settings()
    if "download_dir" in data:
        raw = (data["download_dir"] or "").strip() or str(DEFAULT_DIR)
        d = Path(raw).expanduser()
        if not d.is_absolute():
            return jsonify(error="Please use a full folder path, e.g. /Users/you/Movies"), 400
        try:
            d.mkdir(parents=True, exist_ok=True)
            probe = d / ".videograb-write-test"
            probe.write_text("ok")
            probe.unlink()
        except Exception as e:
            return jsonify(error=f"Can't save to that folder: {e}"), 400
        s["download_dir"] = str(d)
    for k in ("resume_on_start", "close_to_tray", "notify", "auto_update_check", "ask_save", "show_complete", "category_subfolders"):
        if k in data:
            s[k] = bool(data[k])
    for k, lo, hi in (("max_concurrent", 1, 10), ("connections", 1, 16), ("speed_limit_kbps", 0, 10_000_000)):
        if k in data:
            try:
                s[k] = max(lo, min(hi, int(data[k])))
            except (TypeError, ValueError):
                return jsonify(error=f"{k} must be a number"), 400
    login_error = None
    if "start_at_login" in data:          # last, so a failure here doesn't lose the other changes
        want = bool(data["start_at_login"])
        try:
            if DESKTOP["set_login"]:
                DESKTOP["set_login"](want)
            s["start_at_login"] = want
        except Exception as e:
            login_error = f"Couldn't change start-at-login: {e}"
    save_json(SETTINGS_FILE, s)
    dl.LIMITER.rate = int(s.get("speed_limit_kbps") or 0) * 1024
    pump()
    if login_error:
        return jsonify(error=login_error + " (your other options were saved)"), 500
    return jsonify(s)


def pick_folder_dialog(start: str) -> str | None:
    """Show the computer's own 'choose folder' window. Returns a path, or None if cancelled."""
    if sys.platform == "darwin":
        start_as = start.replace("\\", "\\\\").replace('"', '\\"')
        script = (f'set p to POSIX path of (choose folder with prompt "Where should UDM save downloads?" '
                  f'default location (POSIX file "{start_as}"))\nreturn p')
        r = subprocess.run(["osascript", "-e", script], capture_output=True, text=True)
        return r.stdout.strip() or None if r.returncode == 0 else None
    if os.name == "nt":
        ps = ("Add-Type -AssemblyName System.Windows.Forms;"
              "$f=New-Object System.Windows.Forms.FolderBrowserDialog;"
              "$f.Description='Where should UDM save downloads?';$f.ShowNewFolderButton=$true;"
              "$f.SelectedPath='" + start.replace("'", "''") + "';"
              "$o=New-Object System.Windows.Forms.Form -Property @{TopMost=$true};"
              "if($f.ShowDialog($o) -eq 'OK'){[Console]::Out.Write($f.SelectedPath)}")
        r = subprocess.run(["powershell", "-NoProfile", "-STA", "-Command", ps], capture_output=True, text=True,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        return r.stdout.strip() or None
    if shutil.which("zenity"):
        r = subprocess.run(["zenity", "--file-selection", "--directory", f"--filename={start}/"],
                           capture_output=True, text=True)
        return r.stdout.strip() or None
    code = ("import tkinter as t,tkinter.filedialog as f;r=t.Tk();r.withdraw();r.attributes('-topmost',1);"
            f"print(f.askdirectory(initialdir={start!r}) or '')")
    r = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, **NO_WINDOW)
    return r.stdout.strip() or None


@app.post("/api/choose-folder")
def api_choose_folder():
    try:
        path = pick_folder_dialog(str(download_dir()))
    except Exception as e:
        return jsonify(error=f"Couldn't open the folder picker ({e}). Type the folder path instead."), 500
    if not path:
        return jsonify(cancelled=True)
    s = get_settings()
    s["download_dir"] = str(Path(path))
    save_json(SETTINGS_FILE, s)
    return jsonify(s)


MAX_LIST_ITEMS = 3000


def youtube_playlist_url(url: str) -> str | None:
    """A single YouTube video opened from a playlist ('watch?v=…&list=…'): the link to that whole playlist."""
    m = re.search(r"[?&]list=([\w-]{10,})", url)
    if m and ("youtube.com" in url or "youtu.be" in url) and not m[1].startswith(("RD", "UL", "LL", "WL")):
        return f"https://www.youtube.com/playlist?list={m[1]}"   # (mixes / liked / watch later are personal or endless)
    return None


def focus_item(items: list[dict], url: str) -> int | None:
    """The link was one video *inside* a playlist (e.g. a Bilibili part, a video with &list=…): which item it is."""
    path = urllib.parse.urlsplit(url)
    q = urllib.parse.parse_qs(path.query)
    for it in items:
        iid = str(it.get("id") or "")
        if len(iid) >= 5 and (iid in path.path or iid in (q.get("v") or [""])[0]):
            if "p" in q and it.get("url") and f"p={q['p'][0]}" not in it["url"]:
                continue
            return it["n"]
    if "p" in q and q["p"][0].isdigit():         # Bilibili multi-part video: ?p=3
        n = int(q["p"][0])
        if any(it["n"] == n for it in items):
            return n
    return None


def describe_list(raw: dict, url: str) -> dict:
    """A playlist, channel, Pinterest board or carousel -> every item with its title, length, picture and type.
    Picture-only items (most Pinterest pins) get the address of the full-size original picture."""
    items = []
    for i, e in enumerate(raw.get("entries") or []):
        if i >= MAX_LIST_ITEMS:
            break
        if not isinstance(e, dict):
            continue
        kind = e.get("_type") or "video"
        thumbs = sorted([t for t in (e.get("thumbnails") or []) if isinstance(t, dict) and t.get("url")],
                        key=lambda t: (t.get("width") or 0) * (t.get("height") or 0))
        small = next((t["url"] for t in thumbs if (t.get("width") or 0) >= 200), None) or e.get("thumbnail") \
            or (thumbs[-1]["url"] if thumbs else None)
        page = e.get("webpage_url") or (e.get("url") if str(e.get("url") or "").startswith("http") else "") or ""
        video = bool(e.get("formats")) or kind in ("url", "url_transparent") or bool(e.get("duration"))
        item = {"n": i + 1, "id": str(e.get("id") or i + 1), "title": (e.get("title") or "").strip(),
                "duration": e.get("duration"), "thumbnail": small, "type": "video" if video else "image",
                "url": page}
        if not video:
            if not thumbs:
                continue
            big = thumbs[-1]
            item.update(url=big["url"], page=page,
                        size=f"{big.get('width')}×{big.get('height')}" if big.get("width") else "")
        if item["url"]:
            items.append(item)
    plat = detect_platform(url)
    pics = sum(1 for x in items if x["type"] == "image")
    kind = "board" if plat == "Pinterest" else ("playlist" if len(items) > 1 else "post")
    return {"title": raw.get("title") or raw.get("id") or "Playlist", "kind": kind, "platform": plat,
            "focus": focus_item(items, url),
            "uploader": raw.get("uploader") or raw.get("channel") or "", "count": len(items),
            "videos": len(items) - pics, "pictures": pics, "items": items,
            "more": i + 1 >= MAX_LIST_ITEMS if items else False}


@app.post("/api/info")
def api_info():
    data = request.get_json(force=True)
    url = (data.get("url") or "").strip()
    if not url:
        return jsonify(error="Please paste a link."), 400
    want_list = bool(data.get("as_list"))          # "Download playlist" / "Download board" buttons
    youtube = "youtube.com" in url or "youtu.be" in url
    try:
        # Any site: if the link belongs to a playlist / board / collection / multi-part video, show its items.
        # (YouTube single videos opened from a playlist stay single; the window offers "show the whole playlist".)
        o = base_opts(data.get("cookies")) | {"extract_flat": "in_playlist", "noplaylist": youtube and not want_list}
        ref = (data.get("referer") or "").strip()
        if ref.startswith("http"):
            o["http_headers"] = {"Referer": ref}
        with yt_dlp.YoutubeDL(o) as ydl:
            raw = ydl.extract_info(url, download=False, process=False)
            if raw.get("_type") in ("playlist", "multi_video") and raw.get("entries") is not None:
                # A playlist / Pinterest board / carousel: list every item (without reading each one)
                lst = describe_list(raw, url)
                if lst["count"] > 1:
                    first = lst["items"][0]
                    activity("list read", kind=lst["kind"], platform=lst["platform"], items=lst["count"])
                    return jsonify(platform=lst["platform"], title=lst["title"], uploader=lst["uploader"],
                                   thumbnail=first.get("thumbnail"), duration=None, heights=[],
                                   items=lst["count"], has_subtitles=False, list=lst)
            info = ydl.process_ie_result(raw, download=False)
    except Exception as e:
        li = linkedin_video(url) if LINKEDIN.match(url) else None
        if li:
            return jsonify(platform="LinkedIn", title=li["title"], uploader="", thumbnail=li["thumbnail"], duration=None,
                           heights=[], items=1, has_subtitles=False)
        activity("link couldn't be read", url=url, error=str(e).split("\n")[0][:200])
        return jsonify(error=clean_error(e)), 400
    entries = info.get("entries")
    entries = list(entries) if entries is not None else None
    first = (entries[0] if entries else info) or info
    heights = sorted({f.get("height") for f in (first.get("formats") or [])
                      if f.get("height") and f.get("vcodec") not in (None, "none")}, reverse=True)
    return jsonify(
        platform=detect_platform(url),
        title=info.get("title") or first.get("title") or "Untitled",
        uploader=info.get("uploader") or first.get("uploader") or "",
        thumbnail=info.get("thumbnail") or first.get("thumbnail") or
                  ((first.get("thumbnails") or [{}])[-1].get("url")),
        duration=first.get("duration"),
        heights=heights,
        items=len(entries) if entries else 1,
        has_subtitles=bool(first.get("subtitles")) or bool(first.get("automatic_captions")),
        playlist_url=youtube_playlist_url(url),
        not_list=want_list or None,
    )


@app.post("/api/download-list")
def api_download_list():
    """Download several items of a playlist / Pinterest board at once, into a folder named after it.
    Videos go through the video downloader (chosen quality), pictures through the file downloader."""
    data = request.get_json(force=True)
    items = [x for x in (data.get("items") or []) if isinstance(x, dict) and str(x.get("url", "")).startswith("http")]
    if not items:
        return jsonify(error="Choose at least one item."), 400
    title = safe_name(data.get("title") or "") or "Playlist"
    cat = "Images" if data.get("kind") == "board" else ("Music" if data.get("mode") == "audio" else "Video")
    folder = (Path(data["folder"]).expanduser() if data.get("folder") else category_folder(cat)) / title
    folder.mkdir(parents=True, exist_ok=True)
    numbered = bool(data.get("numbered", data.get("kind") == "playlist"))
    width = max(2, len(str(max(int(x.get("n") or 0) for x in items))))
    source = data.get("source") or "app"
    ids = []
    activity("list download", title=title, items=len(items), folder=str(folder), source=source)
    for x in items:
        n = int(x.get("n") or 0)
        base = safe_name(x.get("title") or "") or f"{title} {n:0{width}d}"
        prefix = f"{n:0{width}d} - " if numbered else ""
        if x.get("type") == "image":
            ext = re.search(r"\.(jpe?g|png|gif|webp|avif)(?:$|\?)", x["url"].lower())
            fname = prefix + base + "." + (ext[1] if ext else "jpg")
            d = {"url": x["url"], "kind": "file", "source": source, "filename": fname, "title": base,
                 "referer": x.get("page") or "", "category": "Images", "thumbnail": x.get("thumbnail")}
            job = new_job(d)
            job.update(custom_name=fname, filename_planned=fname, title=base)
        else:
            d = {"url": x["url"], "mode": data.get("mode", "video"), "quality": data.get("quality", "best"),
                 "audio_format": data.get("audio_format", "mp3"), "mac_compat": data.get("mac_compat", True),
                 "cookies": data.get("cookies"), "title": x.get("title") or "", "thumbnail": x.get("thumbnail"),
                 "filename": (prefix + base) if numbered else "", "source": source,
                 "embed_cover": data.get("embed_cover", True), "subtitles": data.get("subtitles", "off"),
                 "save_thumbnail": data.get("save_thumbnail", False)}
            job = new_job(d)
        job["folder"] = str(folder)
        job["list_title"] = title
        enqueue(job, d)
        ids.append(job["id"])
    if source in ("app", "phone"):
        desktop_notify("⬇️ Downloading " + (f"{len(ids)} items" if len(ids) > 1 else "1 item"), title)
    return jsonify(job_ids=ids, job_id=ids[0], folder=str(folder))


@app.post("/api/download")
def api_download():
    data = request.get_json(force=True)
    url = (data.get("url") or "").strip()
    if not url:
        return jsonify(error="Please paste a link."), 400
    try:   # validate times now so mistakes show immediately
        s, e = parse_time(data.get("start")), parse_time(data.get("end"))
        if s is not None and e is not None and e <= s:
            raise ValueError("The end time must be after the start time.")
    except ValueError as err:
        return jsonify(error=str(err)), 400
    data["url"] = url
    job = new_job(data)
    start_or_ask(job, data)
    if job["source"] in ("app", "phone"):
        desktop_notify("⬇️ Download started", job.get("title") or url)
    return jsonify(job_id=job["id"], folder=job["folder"])


@app.post("/api/confirm/<job_id>")
def api_confirm(job_id):
    """Answer of the "Save as" window: start (with folder / name / category), later (paused) or cancel."""
    job = JOBS.get(job_id)
    if not job or job["status"] != "asking":
        return jsonify(error="This download isn't waiting any more."), 404
    d = request.get_json(force=True)
    data = job.get("_data") or {}
    action = d.get("action", "start")
    if action == "cancel":
        JOBS.pop(job_id, None)
        activity("download cancelled before start", job=job_id)
        return jsonify(ok=True)
    if d.get("folder"):
        chosen = str(Path(d["folder"]).expanduser())
        if chosen != job["folder"] or (d.get("category") and d["category"] != job.get("category")):
            job.pop("_cat_folder", None)          # the user picked this: keep it exactly
        job["folder"] = chosen
        Path(job["folder"]).mkdir(parents=True, exist_ok=True)
    if d.get("category"):
        job["category"] = data["category"] = d["category"]
        if d.get("remember_folder") and d.get("folder"):
            s = get_settings()
            s.setdefault("category_folders", {})[d["category"]] = job["folder"]
            save_json(SETTINGS_FILE, s)
    name = (d.get("filename") or "").strip()
    if name:
        if job.get("kind") == "file":
            job.update(custom_name=name, filename_planned=name)
            data["filename"] = name
        else:
            data["filename"] = Path(name).stem if Path(name).suffix.lower() in (".mp4", ".mkv", ".webm", ".mp3", ".m4a") else name
    if action == "later":
        job["status"] = "paused"
        remember(job)
        activity("download saved for later", job=job_id, folder=job["folder"])
    else:
        activity("download confirmed", job=job_id, folder=job["folder"], name=name or None, category=job.get("category"))
        enqueue(job, data)
    return jsonify(ok=True)


@app.get("/api/progress/<job_id>")
def api_progress(job_id):
    job = JOBS.get(job_id) or next((h for h in HISTORY if h.get("id") == job_id), None)
    if not job:
        return jsonify(error="Unknown download"), 404
    return jsonify(public(job))


@app.post("/api/cancel/<job_id>")
def api_cancel(job_id):
    job = JOBS.get(job_id)
    if not job:
        return jsonify(error="Unknown download"), 404
    if job["status"] in ("queued", "paused", "error"):
        drop_partial(job)
        job.update(status="cancelled", error="Cancelled")
        remember(job)
    elif job["status"] not in ("done", "cancelled"):
        job["cancel"] = True
        job["status"] = "cancelling"
    return jsonify(ok=True)


def drop_partial(job):
    part = job.get("_part") or job.get("part")
    if part and job.get("kind") == "file":
        for p in (Path(part), Path(part + ".vgstate")):
            try:
                p.unlink()
            except Exception:
                pass
    else:
        cleanup_leftovers(job)


def load_job(job_id):
    """Get a job, bringing it back from history (e.g. a paused download after a restart)."""
    if job_id in JOBS:
        return JOBS[job_id]
    h = next((h for h in HISTORY if h.get("id") == job_id), None)
    if not h:
        return None
    job = dict(h)
    job.update(cancel=False, _pause=False, _part=h.get("part"), speed="", eta="")
    JOBS[job_id] = job
    return job


@app.post("/api/pause/<job_id>")
def api_pause(job_id):
    job = load_job(job_id)
    if not job:
        return jsonify(error="Unknown download"), 404
    if job["status"] == "queued":
        job["status"] = "paused"
    elif job["status"] in RUNNING_STATES:
        job["_pause"] = True
        job["status"] = "pausing"
    job["resume_next"] = False           # you paused it: don't restart it by itself
    remember(job)
    return jsonify(ok=True)


@app.post("/api/resume/<job_id>")
def api_resume(job_id):
    job = load_job(job_id)
    if not job:
        return jsonify(error="Unknown download"), 404
    if job["status"] in ("paused", "error", "cancelled", "pausing"):
        data = job.get("_data") or dict(job.get("request") or {})
        data.setdefault("url", job["url"])
        job.update(error=None, warning=None)
        if job["status"] == "cancelled":
            job["_part"] = None
        enqueue(job, data)
    return jsonify(ok=True)


def pause_all_for_quit(timeout: float = 10.0) -> int:
    """UDM is closing: pause every download (keeping its progress) so it continues next time.
    Returns how many downloads were paused."""
    n = 0
    for j in list(JOBS.values()):
        if j["status"] == "queued":
            j.update(status="paused", resume_next=True)
            remember(j)
            n += 1
        elif j["status"] in RUNNING_STATES and j["status"] != "cancelling":
            j["_pause"] = True
            j["resume_next"] = True
            j["status"] = "pausing"
            n += 1
    end = time.time() + timeout
    while time.time() < end and any(j["status"] in RUNNING_STATES + ("pausing",) for j in JOBS.values()):
        time.sleep(0.2)
    for j in JOBS.values():               # anything still busy: save it as paused anyway
        if j["status"] in RUNNING_STATES + ("pausing",):
            j.update(status="paused", resume_next=True)
            remember(j)
    return n


def resume_interrupted() -> int:
    """On start: continue downloads that were running when UDM was closed (not ones you paused yourself)."""
    if not get_settings().get("resume_on_start", True):
        return 0
    n = 0
    for h in list(HISTORY):
        if h.get("status") == "paused" and h.get("resume_next"):
            job = load_job(h["id"])
            if job:
                job["resume_next"] = False
                data = dict(job.get("request") or {})
                data.setdefault("url", job["url"])
                enqueue(job, data)
                n += 1
    return n


def startup():
    """Things to do once the server is running (used by the console app and the desktop app)."""
    threading.Thread(target=store_links, daemon=True).start()     # look up add-on install links in the background
    activity("UDM started", version=APP_VERSION, engine=yt_dlp.version.__version__,
             system=sys.platform, packaged=bool(FROZEN) or None)
    if FROZEN:
        threading.Thread(target=engine_watch, daemon=True).start()   # keeps the engine at the newest version
    for b in ("chrome", "firefox"):     # after an update: put the new add-on files where the browser loads them from
        try:
            extension_dir(b)
        except Exception:
            pass
    if get_settings().get("phone_enabled"):
        err = start_phone_server()
        print(f"  Phone access: {'on - ' + phone_info()['url'] if not err else err}", flush=True)
    n = resume_interrupted()
    if n:
        print(f"  Continuing {n} unfinished download(s) from last time.", flush=True)


@app.post("/api/pause-all")
def api_pause_all():
    for j in list(JOBS.values()):
        if j["status"] == "queued":
            j["status"] = "paused"
        elif j["status"] in RUNNING_STATES and j["status"] != "cancelling":
            j["_pause"] = True
            j["status"] = "pausing"
    return jsonify(ok=True)


@app.post("/api/resume-all")
def api_resume_all():
    for h in list(HISTORY):
        if h.get("status") == "paused":
            load_job(h["id"])
    for j in list(JOBS.values()):
        if j["status"] == "paused":
            data = j.get("_data") or dict(j.get("request") or {})
            data.setdefault("url", j["url"])
            enqueue(j, data)
    return jsonify(ok=True)


# ---------------- "Refresh download address" (like IDM) ----------------
def _req_headers(data: dict) -> dict:
    h = dict(data.get("headers") or {})
    ua = h.pop("user_agent", None)
    if ua:
        h["User-Agent"] = ua
    if data.get("referer"):
        h["Referer"] = data["referer"]
    return h


# ---------- details of a stream / video the add-on found (quality, bitrate, length) ----------
_STREAM_INFO: dict = {}


def _iso_duration(v: str) -> float:
    m = re.fullmatch(r"P(?:(\d+(?:\.\d+)?)D)?T?(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?",
                     (v or "").strip())
    if not m:
        return 0.0
    d, h, mi, se = (float(x or 0) for x in m.groups())
    return d * 86400 + h * 3600 + mi * 60 + se


def _hls_attrs(line: str) -> dict:
    return {k.upper(): v.strip('"') for k, v in re.findall(r'([A-Z0-9-]+)=("[^"]*"|[^,]*)', line.split(":", 1)[1])}


def _ffmpeg_probe(url: str, headers: dict) -> dict:
    """Length, picture size and bitrate as ffmpeg sees them (works for video files and streams)."""
    ff = ffmpeg_path()
    if not ff:
        return {}
    cmd = [ff, "-hide_banner", "-rw_timeout", "15000000"]
    hdr = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k.lower() != "user-agent")
    if headers.get("User-Agent"):
        cmd += ["-user_agent", headers["User-Agent"]]
    if hdr:
        cmd += ["-headers", hdr]
    try:
        out = subprocess.run(cmd + ["-i", url], capture_output=True, text=True, errors="ignore", timeout=25,
                             **NO_WINDOW).stderr
    except Exception:
        return {}
    info: dict = {}
    m = re.search(r"Duration: (\d+):(\d+):(\d+(?:\.\d+)?)", out)
    if m:
        info["duration"] = int(m[1]) * 3600 + int(m[2]) * 60 + float(m[3])
    m = re.search(r"Duration:.*?bitrate: (\d+) kb/s", out)
    if m:
        info["bitrate"] = int(m[1]) * 1000
    v = re.search(r"Stream #.*Video: (\w+).*?, (\d{2,5})x(\d{2,5})[^\n]*", out)
    if v:
        info.update(codec=v[1], width=int(v[2]), height=int(v[3]))
        fps = re.search(r"([\d.]+) fps", v[0])
        if fps:
            info["fps"] = float(fps[1])
    return info


def stream_info(url: str, headers: dict) -> dict:
    """What's in a found stream or video: kind, length, live or not, and each quality with its bitrate."""
    key = (url, headers.get("Referer", ""))
    hit = _STREAM_INFO.get(key)
    if hit and time.time() - hit[0] < 600:
        return hit[1]
    info: dict = {"variants": [], "duration": 0, "live": False}
    path = url.split("?")[0].lower()
    text = ""
    if not re.search(r"\.(mp4|m4v|webm|mov|mkv)$", path):
        try:
            with dl._open(url, headers, timeout=15) as r:
                ct = (r.headers.get("Content-Type") or "").lower()
                if "mpegurl" in ct or "dash" in ct or "xml" in ct or re.search(r"\.(m3u8|mpd)$", path) \
                        or int(r.headers.get("Content-Length") or 0) < 3_000_000:
                    text = r.read(3_000_000).decode("utf-8", "ignore")
        except Exception as e:
            info["error"] = str(e)
    if text.lstrip().startswith("#EXTM3U"):
        info["kind"] = "HLS stream"
        lines = [l.strip() for l in text.splitlines()]
        media_pl = None
        for i, l in enumerate(lines):
            if l.startswith("#EXT-X-STREAM-INF"):
                a = _hls_attrs(l)
                w, h = (a.get("RESOLUTION", "x").split("x") + [""])[:2]
                uri = next((x for x in lines[i + 1:] if x and not x.startswith("#")), "")
                info["variants"].append({"width": int(w or 0), "height": int(h or 0),
                                         "bandwidth": int(a.get("AVERAGE-BANDWIDTH") or a.get("BANDWIDTH") or 0),
                                         "fps": float(a.get("FRAME-RATE") or 0) or None, "codecs": a.get("CODECS", ""),
                                         "url": urllib.parse.urljoin(url, uri)})
        if info["variants"]:      # a master playlist: read one quality's playlist for the length
            best = max(info["variants"], key=lambda v: (v["height"], v["bandwidth"]))
            try:
                with dl._open(best["url"], headers, timeout=15) as r:
                    media_pl = r.read(3_000_000).decode("utf-8", "ignore")
            except Exception:
                media_pl = None
        else:
            media_pl = text
        if media_pl:
            info["duration"] = round(sum(float(x) for x in re.findall(r"#EXTINF:([\d.]+)", media_pl)), 2)
            info["live"] = "#EXT-X-ENDLIST" not in media_pl and "#EXT-X-PLAYLIST-TYPE:VOD" not in media_pl
        if not info["variants"]:  # a single-quality playlist: ffmpeg tells its picture size
            p = _ffmpeg_probe(url, headers)
            if p.get("height"):
                bw = p.get("bitrate", 0)
                seg = re.search(r"#EXTINF:([\d.]+)[^\n]*\n(?:#[^\n]*\n)*([^#\s][^\n]*)", media_pl or "")
                if not bw and seg and float(seg[1]) > 0:          # bitrate from the size of the first piece
                    try:
                        size = dl.probe(urllib.parse.urljoin(url, seg[2].strip()), headers).get("size") or 0
                        bw = int(size * 8 / float(seg[1]))
                    except Exception:
                        pass
                info["variants"].append({"width": p["width"], "height": p["height"], "bandwidth": bw,
                                         "fps": p.get("fps"), "codecs": p.get("codec", "")})
    elif "<MPD" in text[:5000]:
        info["kind"] = "DASH stream"
        mpd = re.search(r"<MPD\b[^>]*>", text)
        head = mpd[0] if mpd else ""
        info["live"] = 'type="dynamic"' in head
        m = re.search(r'mediaPresentationDuration="([^"]+)"', head)
        info["duration"] = round(_iso_duration(m[1]), 2) if m else 0
        for rep in re.finditer(r"<Representation\b[^>]*>", text):
            r0 = rep[0]
            h = re.search(r'\bheight="(\d+)"', r0)
            if not h:
                continue                                   # audio
            g = lambda k: (re.search(rf'\b{k}="([^"]+)"', r0) or [None, None])[1]
            fr = g("frameRate") or ""
            fps = (lambda a, b=1: float(a) / float(b))(*fr.split("/")) if fr else None
            info["variants"].append({"width": int(g("width") or 0), "height": int(h[1]),
                                     "bandwidth": int(g("bandwidth") or 0), "fps": fps, "codecs": g("codecs") or ""})
    else:
        info["kind"] = "Video file"
        p = _ffmpeg_probe(url, headers)
        info["duration"] = round(p.get("duration", 0), 2)
        if p.get("height"):
            info["variants"].append({"width": p["width"], "height": p["height"], "bandwidth": p.get("bitrate", 0),
                                     "fps": p.get("fps"), "codecs": p.get("codec", "")})
        try:
            info["size"] = dl.probe(url, headers).get("size") or 0
        except Exception:
            pass
    # one entry per height (keep the best bitrate), best first
    info["parts"] = [v.pop("url") for v in info["variants"] if v.get("url")]   # the single-quality playlists
    best_by_h: dict = {}
    for v in info["variants"]:
        if v["height"] and v["bandwidth"] >= best_by_h.get(v["height"], {}).get("bandwidth", -1):
            best_by_h[v["height"]] = v
    info["variants"] = sorted(best_by_h.values(), key=lambda v: -v["height"])
    if info["variants"] or info["duration"]:
        info.pop("error", None)
        _STREAM_INFO[key] = (time.time(), info)
    return info


@app.post("/api/stream-info")
def api_stream_info():
    data = request.get_json(silent=True) or {}
    url = str(data.get("url") or "")
    if not re.match(r"^https?://", url):
        return jsonify(error="Not a web link"), 400
    return jsonify(stream_info(url, _req_headers(data)))


def refresh_job(job: dict, new_url: str, data: dict) -> tuple[bool, str]:
    """Point a stopped download at a fresh link and continue the same partial file."""
    try:
        info = dl.probe(new_url, _req_headers(data))
    except Exception as e:
        return False, f"That link doesn't work either: {e}"
    if job.get("size") and info.get("size") and int(info["size"]) != int(job["size"]):
        return False, (f"That link is a different file ({human_size(info['size'])}, but this download is "
                       f"{human_size(job['size'])}). Make sure it's the same file.")
    part = job.get("_part") or job.get("part")
    if part and Path(part + ".vgstate").exists():
        try:
            st = json.loads(Path(part + ".vgstate").read_text())
            st["url"] = info["final_url"]
            st["ranges"] = st.get("ranges") and info["ranges"]
            Path(part + ".vgstate").write_text(json.dumps(st))
        except Exception:
            pass
    old = job.get("_data") or dict(job.get("request") or {})
    newdata = dict(old, url=new_url)
    if data.get("headers"):
        newdata["headers"] = data["headers"]
    if data.get("referer"):
        newdata["referer"] = data["referer"]
    job.update(url=new_url, needs_refresh=False, awaiting_refresh=False, error=None, _part=part)
    job["request"] = {k: v for k, v in newdata.items() if k != "headers"}
    enqueue(job, newdata)
    return True, "ok"


@app.post("/api/refresh/<job_id>")
def api_refresh(job_id):
    """Use a new link (pasted, or caught from the browser) for a download whose link expired."""
    job = load_job(job_id)
    if not job:
        return jsonify(error="Unknown download"), 404
    data = request.get_json(silent=True) or {}
    url = (data.get("url") or "").strip()
    if not url.startswith(("http://", "https://")):
        return jsonify(error="Paste a link that starts with http:// or https://"), 400
    ok, msg = refresh_job(job, url, data)
    return (jsonify(ok=True), 200) if ok else (jsonify(error=msg), 409)


@app.post("/api/refresh-wait/<job_id>")
def api_refresh_wait(job_id):
    """Wait for the user to click the download link again in the browser; the add-on hands it to us."""
    job = load_job(job_id)
    if not job:
        return jsonify(error="Unknown download"), 404
    if job["status"] not in ("error", "paused"):
        return jsonify(error="This download doesn't need a new link."), 400
    job.update(awaiting_refresh=True, awaiting_since=time.time(), needs_refresh=True)
    page = (job.get("request") or {}).get("referer") or ""
    return jsonify(ok=True, page=page)


def match_waiting_refresh(url: str, data: dict):
    """If a download is waiting for a fresh link and this new download is the same file, refresh it."""
    waiting = [j for j in JOBS.values() if j.get("awaiting_refresh") and j.get("needs_refresh")
               and j["status"] in ("error", "paused") and time.time() - j.get("awaiting_since", 0) < 1800]
    if not waiting:
        return None
    try:
        info = dl.probe(url, _req_headers(data))
    except Exception:
        return None
    for j in waiting:
        same_size = j.get("size") and info.get("size") and int(info["size"]) == int(j["size"])
        same_name = (info.get("filename") or "").lower() == (j.get("filename_planned") or j.get("title") or "").lower()
        if same_size or (same_name and not j.get("size")):
            ok, _ = refresh_job(j, url, data)
            if ok:
                return j
    return None


@app.get("/api/desktop")
def api_desktop():
    return jsonify(desktop=DESKTOP["active"], tray=DESKTOP["tray"],
                   os="windows" if os.name == "nt" else "mac" if sys.platform == "darwin" else "linux")


@app.post("/api/show-window")
def api_show_window():
    """A second copy of UDM was started: bring the existing window to the front instead."""
    payload = request.get_json(silent=True) or {}     # e.g. {"view": "video", "url": ...}
    if DESKTOP["show"]:
        DESKTOP["show"](payload)
    return jsonify(ok=True, desktop=DESKTOP["active"])


@app.post("/api/quit")
def api_quit():
    """Quit the desktop app (downloads pause and continue next time). Used by installers / updates."""
    if not DESKTOP["quit"]:
        return jsonify(error="Only the UDM desktop app can be quit this way"), 400
    threading.Timer(0.3, DESKTOP["quit"]).start()      # answer first, then quit
    return jsonify(ok=True)


@app.post("/api/notify")
def api_notify():
    d = request.get_json(silent=True) or {}
    desktop_notify(str(d.get("title", "UDM"))[:80], str(d.get("body", ""))[:200])
    return jsonify(ok=True)


@app.post("/api/open-url")
def api_open_url():
    """Open a web page in the computer's normal browser (used by the desktop app)."""
    url = ((request.get_json(silent=True) or {}).get("url") or "").strip()
    if not url.startswith(("http://", "https://")):
        return jsonify(error="Not a web link"), 400
    webbrowser.open(url)
    return jsonify(ok=True)


@app.post("/api/fetch")
def api_fetch():
    """Download ANY file (zip, pdf, exe, music, images ...) with several connections - like IDM."""
    data = request.get_json(force=True)
    one = (data.get("url") or "").strip()
    if one and "\n" not in one and " " not in one:
        j = match_waiting_refresh(one, data)
        if j:
            return jsonify(job_id=j["id"], job_ids=[j["id"]], refreshed=True, title=j.get("title"))
    urls = [u.strip() for u in re.split(r"[\s]+", data.get("url") or "") if u.strip().startswith(("http://", "https://", "ftp://"))]
    if not urls:
        return jsonify(error="Please enter a link that starts with http:// or https://"), 400
    ids = []
    for i, u in enumerate(urls):
        d = dict(data, url=u, kind="file", source=data.get("source") or "app")
        name = (data.get("filename") or "").strip()
        if name and len(urls) > 1:
            name = f"{name} {i + 1}"
        guess = dl.safe_filename(name) if name else u.split("?")[0].rstrip("/").rsplit("/", 1)[-1]
        d["category"] = dl.category_for(guess)
        job = new_job(d)
        job.update(custom_name=name or None, title=data.get("title") or "", filename_planned=name or None)
        if data.get("folder"):
            job["folder"] = str(Path(data["folder"]).expanduser())
        if data.get("start_paused"):
            job["_data"] = d
            job["status"] = "paused"
            remember(job)
        else:
            start_or_ask(job, d)
        ids.append(job["id"])
    if (data.get("source") or "app") in ("app", "phone") and not data.get("start_paused"):
        desktop_notify("⬇️ Download started", f"{len(ids)} files" if len(ids) > 1 else (data.get("filename") or urls[0].split("?")[0].rsplit("/", 1)[-1]))
    return jsonify(job_ids=ids, job_id=ids[0])


@app.post("/api/delete/<job_id>")
def api_delete(job_id):
    """Remove a download from the list; with {"with_file": true} also delete the file from the computer."""
    job = load_job(job_id)
    if not job:
        return jsonify(error="Unknown download"), 404
    if job["status"] in RUNNING_STATES:
        job["cancel"] = True
        time.sleep(1.0)
    drop_partial(job)
    if (request.get_json(silent=True) or {}).get("with_file"):
        for f in job.get("files") or ([job["file"]] if job.get("file") else []):
            try:
                Path(f).unlink()
            except Exception:
                pass
    JOBS.pop(job_id, None)
    with LOCK:
        HISTORY[:] = [h for h in HISTORY if h.get("id") != job_id]
        save_json(HISTORY_FILE, HISTORY)
    return jsonify(ok=True)


@app.get("/api/jobs")
def api_jobs():
    active = [public(j) for j in JOBS.values() if j["status"] not in ("done", "error", "cancelled")]
    ids = {j["id"] for j in active}
    mem = {j["id"]: j for j in JOBS.values()}
    hist = [public(mem.get(h["id"], h) | {"cancel": False}) for h in HISTORY if h.get("id") not in ids]
    n = 500 if request.args.get("all") else 60
    stats = {"speed_bps": sum(j.get("speed_bps") or 0 for j in JOBS.values() if j["status"] == "downloading"),
             "running": len(active)}
    return jsonify(jobs=sorted(active, key=lambda j: -j["ts"]) + hist[:n], stats=stats,
                   categories=list(dl.CATEGORIES) + ["Other"])


@app.post("/api/clear-history")
def api_clear_history():
    with LOCK:
        HISTORY.clear()
        save_json(HISTORY_FILE, HISTORY)
    return jsonify(ok=True)


def find_job_file(job_id):
    job = JOBS.get(job_id or "") or next((h for h in HISTORY if h.get("id") == job_id), None)
    if job and job.get("file") and Path(job["file"]).exists():
        return job["file"]
    return None


@app.get("/api/file/<job_id>")
def api_file(job_id):
    f = find_job_file(job_id)
    if not f:
        return "File not found", 404
    return send_file(f, as_attachment=request.args.get("inline") != "1", conditional=True)


@app.post("/api/open-folder")
def api_open_folder():
    """Open the downloads folder, or reveal one finished download (job_id) in Finder/Explorer."""
    data = request.get_json(silent=True) or {}
    target = find_job_file(data.get("job_id"))
    folder = str(download_dir())
    try:
        if sys.platform.startswith("win"):
            if target:
                subprocess.Popen(["explorer", "/select,", target])
            else:
                os.startfile(folder)  # type: ignore[attr-defined]
        elif sys.platform == "darwin":
            subprocess.Popen(["open", "-R", target] if target else ["open", folder])
        else:
            subprocess.Popen(["xdg-open", str(Path(target).parent) if target else folder])
    except Exception as e:
        return jsonify(error=str(e)), 500
    return jsonify(ok=True)


@app.post("/api/open-file")
def api_open_file():
    """Play / open a finished download with the computer's default app."""
    target = find_job_file((request.get_json(silent=True) or {}).get("job_id"))
    if not target:
        return jsonify(error="That file isn't there anymore."), 404
    try:
        if sys.platform.startswith("win"):
            os.startfile(target)  # type: ignore[attr-defined]
        elif sys.platform == "darwin":
            subprocess.Popen(["open", target])
        else:
            subprocess.Popen(["xdg-open", target])
    except Exception as e:
        return jsonify(error=str(e)), 500
    return jsonify(ok=True)


@app.post("/api/retry/<job_id>")
def api_retry(job_id):
    old = JOBS.get(job_id) or next((h for h in HISTORY if h.get("id") == job_id), None)
    if not old or not old.get("request"):
        return jsonify(error="Can't retry this one - please start it again."), 404
    data = dict(old["request"])
    data["source"] = old.get("source") or "app"
    data.setdefault("title", old.get("title") or "")
    job = new_job(data)
    enqueue(job, data)
    return jsonify(job_id=job["id"])


@app.post("/api/remove/<job_id>")
def api_remove(job_id):
    """Remove an entry from the list (the file itself is kept)."""
    job = JOBS.get(job_id)
    if job and job["status"] not in ("done", "error", "cancelled"):
        return jsonify(error="Cancel it first."), 400
    JOBS.pop(job_id, None)
    with LOCK:
        HISTORY[:] = [h for h in HISTORY if h.get("id") != job_id]
        save_json(HISTORY_FILE, HISTORY)
    return jsonify(ok=True)


EXT_SEEN: dict = {}


@app.post("/api/extension-hello")
def api_extension_hello():
    """The browser add-on says hello when it's installed/started, so the app can show 'installed ✓'."""
    d = request.get_json(silent=True) or {}
    EXT_SEEN.update(version=str(d.get("version", ""))[:20], browser=str(d.get("browser", ""))[:40], ts=time.time())
    return jsonify(ok=True, app_version=VERSION_LABEL)


REPO = "PixelMonkLab/UDM-Universal-Download-Manager-"
STORE_LINKS_URL = f"https://raw.githubusercontent.com/{REPO}/main/store/links.json"
_LINKS = {"t": 0, "data": None}


def store_links() -> dict:
    """One-click install links (add-on stores). Read from GitHub once a day, so new store
    approvals reach every UDM without an update. Falls back to the copy that came with UDM."""
    if _LINKS["data"] is not None and time.time() - _LINKS["t"] < 86400:
        return _LINKS["data"]
    data = {}
    try:
        import ssl, urllib.request
        ctx = ssl.create_default_context(cafile=os.environ.get("SSL_CERT_FILE") or None)
        with urllib.request.urlopen(STORE_LINKS_URL, timeout=4, context=ctx) as r:
            data = json.load(r)
    except Exception:
        data = load_json(HERE / "store" / "links.json", {}) or load_json(Path(__file__).resolve().parent / "store" / "links.json", {})
    clean = {k: v for k, v in data.items() if k in ("firefox", "edge", "chrome") and isinstance(v, str)
             and v.startswith("https://")}
    xpi = signed_firefox_addon()
    if xpi:
        clean["firefox_xpi"] = xpi
    _LINKS.update(t=time.time(), data=clean)
    return clean


def signed_firefox_addon() -> str:
    """Link to the Mozilla-signed Firefox add-on in the newest release (installs permanently), if there is one."""
    try:
        import ssl, urllib.request
        ctx = ssl.create_default_context(cafile=os.environ.get("SSL_CERT_FILE") or None)
        req = urllib.request.Request(f"https://api.github.com/repos/{REPO}/releases/latest",
                                     headers={"Accept": "application/vnd.github+json", "User-Agent": "UDM"})
        with urllib.request.urlopen(req, timeout=5, context=ctx) as r:
            assets = json.load(r).get("assets") or []
        return next((a["browser_download_url"] for a in assets if a.get("name") == "UDM-addon-firefox.xpi"), "")
    except Exception:
        return ""


def firefox_path() -> str | None:
    """Where Firefox is installed (None if it isn't)."""
    if os.name == "nt":
        import winreg
        for hive in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
            try:
                with winreg.OpenKey(hive, r"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\firefox.exe") as k:
                    p = winreg.QueryValue(k, None)
                    if p and Path(p).exists():
                        return p
            except OSError:
                pass
        for base in (os.environ.get("ProgramFiles", r"C:\Program Files"), os.environ.get("ProgramFiles(x86)", ""),
                     os.environ.get("LOCALAPPDATA", "")):
            p = Path(base or "-") / "Mozilla Firefox" / "firefox.exe"
            if p.exists():
                return str(p)
        return None
    if sys.platform == "darwin":
        for p in ("/Applications/Firefox.app", str(Path.home() / "Applications" / "Firefox.app")):
            if Path(p).exists():
                return p
        return None
    return shutil.which("firefox")


@app.post("/api/open-in-browser")
def api_open_in_browser():
    """Open a link in a specific browser (used to install the signed add-on in Firefox)."""
    data = request.get_json(silent=True) or {}
    url = str(data.get("url") or "")
    if not url.startswith("https://"):
        return jsonify(error="Only https links can be opened"), 400
    if data.get("browser") != "firefox":
        webbrowser.open(url)
        return jsonify(ok=True)
    ff = firefox_path()
    if not ff:
        return jsonify(error="Firefox isn't installed on this computer."), 404
    try:
        if sys.platform == "darwin":
            subprocess.Popen(["open", "-a", ff, url])
        else:
            subprocess.Popen([ff, url], **NO_WINDOW)
    except Exception as e:
        return jsonify(error=f"Couldn't open Firefox: {e}"), 500
    return jsonify(ok=True)


@app.get("/api/extension")
def api_extension():
    seen = dict(EXT_SEEN, recent=bool(EXT_SEEN) and time.time() - EXT_SEEN.get("ts", 0) < 600) if EXT_SEEN else None
    return jsonify(chrome=str(extension_dir("chrome")), firefox=str(extension_dir("firefox")),
                   version=VERSION_LABEL, seen=seen, store=store_links())


@app.get("/favicon.png")
def favicon():
    f = HERE / "extension-chrome" / "icons" / "128.png"
    return send_file(f) if f.exists() else ("", 404)


@app.post("/api/reveal-extension")
def api_reveal_extension():
    browser = (request.get_json(silent=True) or {}).get("browser", "chrome")
    d = extension_dir(browser)
    target = d / "manifest.json" if browser == "firefox" else d
    try:
        if sys.platform == "darwin":
            subprocess.Popen(["open", "-R", str(target)])
        elif os.name == "nt":
            subprocess.Popen(["explorer", "/select,", str(target)])
        else:
            subprocess.Popen(["xdg-open", str(d.parent)])
    except Exception as e:
        return jsonify(error=str(e)), 500
    return jsonify(ok=True, path=str(d))


@app.get("/api/phone")
def api_phone_get():
    return jsonify(phone_info())


@app.post("/api/phone")
def api_phone_set():
    data = request.get_json(silent=True) or {}
    s = get_settings()
    if data.get("reset") or not s.get("phone_key"):
        s["phone_key"] = secrets.token_urlsafe(9)
    if "enabled" in data:
        s["phone_enabled"] = bool(data["enabled"])
    save_json(SETTINGS_FILE, s)
    if s.get("phone_enabled"):
        err = start_phone_server()
        if err:
            s["phone_enabled"] = False
            save_json(SETTINGS_FILE, s)
    else:
        stop_phone_server()
    return jsonify(phone_info())


@app.get("/api/test-download")
def api_test_download():
    """A harmless 8 MB test file, so you can check that browser downloads are taken over by UDM."""
    f = DATA_DIR / "UDM-test-file.bin"
    if not f.exists() or f.stat().st_size != 8 * 1024 * 1024:
        f.write_bytes(os.urandom(8 * 1024 * 1024))
    return send_file(f, as_attachment=True, download_name="UDM-test-file.bin", conditional=True)


@app.get("/manager")
def manager_page():
    html = page_html("manager.html")
    return Response(html.replace("{{VERSION}}", VERSION_LABEL), mimetype="text/html")


@app.get("/m")
def mobile_page():
    html = page_html("mobile.html")
    key = get_settings().get("phone_key", "") if (is_local_request() or phone_key_ok()) else ""
    return Response(html.replace("{{VERSION}}", VERSION_LABEL).replace("{{KEY}}", key), mimetype="text/html")


@app.get("/")
def index():
    html = page_html("ui.html")
    return Response(html.replace("{{PORT}}", str(APP_PORT)).replace("{{VERSION}}", VERSION_LABEL), mimetype="text/html")


def fix_old():
    """Convert videos already in the download folder so QuickTime / Preview can play them."""
    ff = ffmpeg_path()
    folder = download_dir()
    print(f"Checking {folder}\n")
    vids = [p for p in folder.iterdir() if p.suffix.lower() in (".mp4", ".mkv", ".webm", ".mov")]
    for p in vids:
        v, a = probe_codecs(p, ff)
        if v == "h264" and a in (None, "aac", "mp3") and p.suffix.lower() == ".mp4":
            print("  OK        ", p.name)
            continue
        print("  Converting", p.name, f"({v}/{a}) ...", flush=True)
        try:
            print("  Done ->   ", make_mac_compatible(p, ff).name)
        except Exception as e:
            print("  Failed:   ", e)
    print("\nAll done.")


if __name__ == "__main__":
    if "--fix-old" in sys.argv:
        fix_old()
        sys.exit(0)
    url = f"http://127.0.0.1:{APP_PORT}"
    threading.Timer(0.5, startup).start()
    import atexit
    atexit.register(lambda: pause_all_for_quit(5))
    print(f"\n  UDM {VERSION_LABEL} (engine {yt_dlp.version.__version__}) is running at {url}\n  Saving to: {download_dir()}\n  Keep this window open. Close it to stop.\n", flush=True)
    if "--no-browser" not in sys.argv:
        threading.Timer(1.2, lambda: webbrowser.open(url)).start()
    import logging
    logging.getLogger("werkzeug").setLevel(logging.ERROR)   # keep the window tidy
    import flask.cli
    flask.cli.show_server_banner = lambda *a, **k: None
    try:
        app.run(host="127.0.0.1", port=APP_PORT, debug=False, threaded=True)
    except KeyboardInterrupt:
        print("\n  Pausing downloads - they continue next time you start UDM ...", flush=True)
        pause_all_for_quit(8)
    except OSError as e:
        print(f"\n  Couldn't start: {e}\n  UDM may already be running - open http://127.0.0.1:{APP_PORT}")
        if FROZEN:
            webbrowser.open(url)
            input("  Press Enter to close...")
