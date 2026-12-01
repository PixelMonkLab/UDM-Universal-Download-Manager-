"""
UDM updates: find the newest GitHub release, download the right file for this computer, check it, and
swap the app for the new version (after UDM quits). Used by the desktop app (udm_qt.py) and the engine.

Only the installed desktop app replaces itself (Windows UDM.exe folder, Mac UDM.app, Linux UDM folder).
Run from source, UDM only tells about new versions.
"""
from __future__ import annotations

import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile
from pathlib import Path

REPO = "PixelMonkLab/UDM-Universal-Download-Manager-"
RELEASES_URL = f"https://github.com/{REPO}/releases/latest"
# UDM_UPDATE_API may point to a local test release (only http://127.0.0.1 is accepted besides GitHub)
API_URL = os.environ.get("UDM_UPDATE_API") or f"https://api.github.com/repos/{REPO}/releases/latest"
IS_WIN, IS_MAC = os.name == "nt", sys.platform == "darwin"
STATE_DIR = Path.home() / ".udm"


def log(*a):
    try:
        STATE_DIR.mkdir(parents=True, exist_ok=True)
        with open(STATE_DIR / "update.log", "a", encoding="utf-8") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + " ".join(str(x) for x in a) + "\n")
    except Exception:
        pass


def version_tuple(v: str) -> tuple:
    """'v1.2.10-beta' -> (1, 2, 10, 0); a final release counts higher than a beta of the same number."""
    v = (v or "").strip().lstrip("vV")
    nums = [int(x) for x in re.findall(r"\d+", v.split("-")[0])][:4]
    nums += [0] * (3 - len(nums))
    pre = v.split("-", 1)[1].lower() if "-" in v else ""
    stage = 0 if pre.startswith("alpha") else 1 if pre.startswith("beta") else 2 if pre.startswith("rc") else 3
    return tuple(nums[:3]) + (stage,)


def pretty(v: str) -> str:
    """'1.1.2-beta' -> '1.1.2 Beta'"""
    v = (v or "").lstrip("vV")
    return " ".join(x.capitalize() if i else x for i, x in enumerate(v.split("-", 1)))


def is_newer(latest: str, current: str) -> bool:
    return version_tuple(latest) > version_tuple(current)


def asset_name() -> str | None:
    """Which release file is this computer's app."""
    if os.environ.get("UDM_UPDATE_ASSET"):          # tests: a local test release
        return os.environ["UDM_UPDATE_ASSET"]
    if IS_WIN:
        return "UDM-Windows.zip"
    if IS_MAC:
        return "UDM-Mac-AppleSilicon.zip" if platform.machine().lower() in ("arm64", "aarch64") else "UDM-Mac-Intel.zip"
    return None            # Linux runs the Python version


def install_location() -> Path | None:
    """The installed app: the UDM folder (Windows/Linux) or UDM.app (Mac). None when running from source."""
    if not getattr(sys, "frozen", False):
        return None
    exe = Path(sys.executable).resolve()
    if IS_MAC:
        app = exe.parents[2]
        return app if app.suffix == ".app" else None
    return exe.parent


def can_self_update() -> tuple[bool, str]:
    loc = install_location()
    if loc is None:
        return False, "UDM runs from its source files here - download the new version from GitHub."
    if not asset_name():
        return False, "Automatic updates are for the Windows and Mac apps."
    if IS_MAC and "/AppTranslocation/" in str(loc):
        return False, "Move UDM into your Applications folder first (drag it there in Finder), then open it again."
    if not os.access(loc.parent, os.W_OK) or not os.access(loc, os.W_OK):
        return False, f"UDM can't write to its folder ({loc.parent}). Download the new version from GitHub."
    return True, ""


def ssl_context():
    """Trust the computer's own certificates AND the ones that come with UDM (certifi).
    The packaged Mac app can't see the system's list, and some networks/antivirus use their own - so use both."""
    import ssl
    ctx = ssl.create_default_context()                 # the computer's certificates (where Python can read them)
    for extra in (os.environ.get("SSL_CERT_FILE"), _certifi()):
        if extra and os.path.exists(extra):
            try:
                ctx.load_verify_locations(cafile=extra)
            except Exception:
                pass
    return ctx


def _certifi() -> str:
    try:
        import certifi
        return certifi.where()
    except Exception:
        return ""


def _get(url: str, timeout=20):
    if not (url.startswith("https://") or url.startswith("http://127.0.0.1")):
        raise ValueError("refusing a non-https update link")
    req = urllib.request.Request(url, headers={"User-Agent": "UDM-updater", "Accept": "application/vnd.github+json"})
    return urllib.request.urlopen(req, timeout=timeout, context=ssl_context())


def whats_new(notes: str) -> str:
    """The release text without the download table (that's for the GitHub page)."""
    cut = re.search(r"^#{2,4} .*(which file|how to install|install)", notes or "", re.I | re.M)
    text = (notes[:cut.start()] if cut else notes or "").strip()
    return re.sub(r"^#{1,2} .*UDM.*\n+", "", text, count=1).strip()     # the title is shown above already


def check(current: str) -> dict:
    """{'newer': bool, 'version', 'tag', 'notes', 'url' (release page), 'asset': {...} or None}"""
    with _get(API_URL) as r:
        rel = json.load(r)
    tag = rel.get("tag_name") or ""
    want = asset_name()
    asset = next((a for a in rel.get("assets") or [] if a.get("name") == want), None)
    return {"newer": is_newer(tag, current), "version": tag.lstrip("vV"), "tag": tag, "name": rel.get("name") or tag,
            "notes": whats_new(rel.get("body") or ""), "url": rel.get("html_url") or RELEASES_URL,
            "asset": {"name": asset["name"], "url": asset["browser_download_url"], "size": asset.get("size") or 0,
                      "digest": asset.get("digest") or ""} if asset else None}


def download(asset: dict, progress=None, cancelled=lambda: False) -> Path:
    """Download the release file to a temporary folder and check it is complete and unchanged."""
    work = Path(tempfile.mkdtemp(prefix="udm-update-"))
    dest = work / asset["name"]
    h = hashlib.sha256()
    got = 0
    with _get(asset["url"], timeout=60) as r, open(dest, "wb") as f:
        total = int(r.headers.get("Content-Length") or asset.get("size") or 0)
        while True:
            if cancelled():
                raise InterruptedError("Update cancelled")
            chunk = r.read(256 * 1024)
            if not chunk:
                break
            f.write(chunk)
            h.update(chunk)
            got += len(chunk)
            if progress:
                progress(got, total)
    if asset.get("size") and got != asset["size"]:
        raise IOError(f"The download is incomplete ({got} of {asset['size']} bytes) - try again.")
    want = (asset.get("digest") or "").split(":", 1)[-1].lower()
    if want and h.hexdigest() != want:
        raise IOError("The downloaded file doesn't match GitHub's fingerprint - not installing it.")
    log("downloaded", asset["name"], got, "bytes, sha256 ok" if want else "bytes")
    return dest


def unpack(zip_path: Path) -> Path:
    """Unzip the update and return the new app inside it (UDM folder or UDM.app)."""
    out = zip_path.parent / "new"
    if IS_MAC:     # ditto keeps the app's permissions and signature intact
        subprocess.run(["ditto", "-x", "-k", str(zip_path), str(out)], check=True)
        app = next(out.rglob("UDM.app"), None)
        if not app or not (app / "Contents" / "MacOS" / "UDM").exists():
            raise IOError("The update doesn't contain UDM.app")
        return app
    with zipfile.ZipFile(zip_path) as z:
        bad = z.testzip()
        if bad:
            raise IOError(f"The update file is damaged ({bad})")
        for m in z.namelist():                 # never write outside the folder
            if m.startswith(("/", "\\")) or ".." in Path(m).parts:
                raise IOError("The update file has unsafe paths")
        z.extractall(out)
    exe = "UDM.exe" if IS_WIN else "UDM"
    found = next((p.parent for p in out.rglob(exe) if (p.parent / "_internal").is_dir()), None)
    if not found:
        raise IOError(f"The update doesn't contain {exe}")
    if not IS_WIN:
        os.chmod(found / exe, 0o755)
    return found


def start_swap(new_app: Path, pid: int, relaunch_args=()) -> None:
    """Start a small helper that waits for UDM (pid) to quit, puts the new version in place, and opens it."""
    loc = install_location()
    if loc is None:
        raise RuntimeError("not an installed app")
    logf = STATE_DIR / "update.log"
    args = " ".join(relaunch_args)
    if IS_WIN:
        old = loc / "_internal.old"
        ps = f"""
$ErrorActionPreference = 'Continue'
$log = '{logf}'
function L($m) {{ Add-Content -Path $log -Value ((Get-Date -Format 'yyyy-MM-dd HH:mm:ss ') + $m) }}
L 'helper: started, waiting for UDM to quit'
try {{ Wait-Process -Id {pid} -Timeout 60 -ErrorAction SilentlyContinue }} catch {{}}
Start-Sleep -Milliseconds 500
L 'helper: replacing {loc}'
if (Test-Path '{old}') {{ Remove-Item -Recurse -Force '{old}' -ErrorAction SilentlyContinue }}
$moved = $false
for ($i = 0; $i -lt 20 -and -not $moved; $i++) {{
  try {{ Rename-Item -Path '{loc / "_internal"}' -NewName '_internal.old' -ErrorAction Stop; $moved = $true }}
  catch {{ Start-Sleep -Milliseconds 500 }}
}}
robocopy '{new_app}' '{loc}' /E /R:5 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null
$code = $LASTEXITCODE
if ($code -ge 8) {{
  L "helper: copy failed (robocopy $code) - restoring the old version"
  if ($moved) {{ Remove-Item -Recurse -Force '{loc / "_internal"}' -ErrorAction SilentlyContinue; Rename-Item -Path '{old}' -NewName '_internal' }}
}} else {{ L 'helper: new version in place' }}
Start-Process -FilePath '{loc / "UDM.exe"}' {('-ArgumentList ' + repr(args)) if args else ''}
"""
        script = new_app.parent.parent / "swap.ps1"
        script.write_text(ps, encoding="utf-8-sig")
        # a hidden console of its own (PowerShell may not run without any console), its own process group,
        # and - where allowed - outside UDM's job, so it keeps running when UDM quits
        cmd = ["powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", str(script)]
        base = 0x00000200 | 0x08000000                  # NEW_PROCESS_GROUP, NO_WINDOW
        try:
            subprocess.Popen(cmd, creationflags=base | 0x01000000, close_fds=True,   # + BREAKAWAY_FROM_JOB
                             stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except OSError:
            subprocess.Popen(cmd, creationflags=base, close_fds=True,
                             stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    else:
        q = lambda p: "'" + str(p).replace("'", "'\\''") + "'"
        old = loc.parent / (loc.name + ".old-udm")
        if IS_MAC:
            put = f"ditto {q(new_app)} {q(loc)}"
            run = f"open {q(loc)}" + (f" --args {args}" if args else "")
        else:
            put = f"cp -a {q(new_app)} {q(loc)}"
            run = f"nohup {q(loc / 'UDM')} {args} >/dev/null 2>&1 &"
        sh = f"""#!/bin/sh
L() {{ echo "$(date '+%Y-%m-%d %H:%M:%S') $1" >> {q(logf)}; }}
L "helper: started, waiting for UDM to quit"
i=0; while kill -0 {pid} 2>/dev/null && [ $i -lt 120 ]; do sleep 0.5; i=$((i+1)); done
sleep 0.5
L "helper: replacing {loc}"
rm -rf {q(old)}
if mv {q(loc)} {q(old)} && {put}; then
  L "helper: new version in place"; rm -rf {q(old)}
else
  L "helper: copy failed - restoring the old version"; rm -rf {q(loc)}; mv {q(old)} {q(loc)}
fi
{run}
"""
        script = new_app.parent.parent / "swap.sh" if not IS_MAC else new_app.parents[1] / "swap.sh"
        script.write_text(sh, encoding="utf-8")
        os.chmod(script, 0o755)
        subprocess.Popen(["/bin/sh", str(script)], start_new_session=True, close_fds=True,
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    log("helper started for", loc, "pid", pid)


def cleanup_after_update() -> None:
    """Remove what the previous version left behind (Windows keeps the old files until UDM restarts)."""
    loc = install_location()
    if loc and IS_WIN:
        shutil.rmtree(loc / "_internal.old", ignore_errors=True)
