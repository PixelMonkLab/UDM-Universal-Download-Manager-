"""
Quick test of the update helper that swaps the app files (runs on Windows, Mac and Linux in ~1 minute).

Makes a fake installed app (an "old" folder) and a fake new version, starts a stand-in "UDM" process,
asks udm_update.start_swap to replace the app once that process quits, then checks the result.
    python tools/test_update_swap.py
"""
from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import udm_update  # noqa: E402

IS_WIN, IS_MAC = os.name == "nt", sys.platform == "darwin"
fails = []


def check(name, ok, info=""):
    print(("PASS " if ok else "FAIL ") + name, info, flush=True)
    if not ok:
        fails.append(name)


def make_app(root: Path, marker: str, flag: Path) -> Path:
    """A fake app: Windows/Linux = UDM folder with UDM(.exe) + _internal; Mac = UDM.app bundle."""
    if IS_MAC:
        app = root / "UDM.app"
        (app / "Contents" / "MacOS").mkdir(parents=True)
        exe = app / "Contents" / "MacOS" / "UDM"
        # a real tiny app: when opened it writes a file so the test can see it started
        exe.write_text(f"#!/bin/sh\necho started > '{flag}'\n")
        os.chmod(exe, 0o755)
        (app / "Contents" / "Info.plist").write_text(
            '<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>CFBundleExecutable</key>'
            '<string>UDM</string><key>CFBundleIdentifier</key><string>test.udm.swap</string></dict></plist>')
        (app / "Contents" / "Resources").mkdir()
        (app / "Contents" / "Resources" / "marker.txt").write_text(marker)
        return app
    app = root / "UDM"
    (app / "_internal").mkdir(parents=True)
    (app / "_internal" / "marker.txt").write_text(marker)
    if IS_WIN:
        # stand-in UDM.exe: a copy of cmd.exe is enough to see that the helper started it
        shutil.copy(Path(os.environ["SystemRoot"]) / "System32" / "where.exe", app / "UDM.exe")
    else:
        (app / "UDM").write_text(f"#!/bin/sh\necho started > '{flag}'\n")
        os.chmod(app / "UDM", 0o755)
    return app


def marker_of(app: Path) -> str:
    f = app / ("Contents/Resources/marker.txt" if IS_MAC else "_internal/marker.txt")
    return f.read_text() if f.exists() else "(missing)"


def main():
    base = Path(tempfile.mkdtemp(prefix="udm-swap-"))
    old = make_app(base / "installed", "OLD", base / "old-started.txt")
    new = make_app(base / "update" / "new", "NEW", base / "started.txt")
    os.environ["HOME"] = str(base)                               # keep the log in the test folder
    udm_update.STATE_DIR = base / ".udm"
    udm_update.STATE_DIR.mkdir()
    udm_update.install_location = lambda: old                   # pretend 'old' is the installed app

    # a stand-in for the running UDM: the helper must wait for it to quit
    stand_in = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(4)"])
    udm_update.start_swap(new, stand_in.pid)
    time.sleep(1.5)
    check("helper waits while UDM is still running", marker_of(old) == "OLD", marker_of(old))
    stand_in.wait()
    for _ in range(60):
        if marker_of(old) == "NEW":
            break
        time.sleep(1)
    log = (udm_update.STATE_DIR / "update.log").read_text(encoding="utf-8", errors="replace") \
        if (udm_update.STATE_DIR / "update.log").exists() else ""
    print(log)
    check("helper started", "helper: started" in log)
    check("new version in place", marker_of(old) == "NEW" and "new version in place" in log, marker_of(old))
    if IS_WIN:
        time.sleep(3)
        check("old files kept aside for clean-up", (old / "_internal.old" / "marker.txt").exists())
        check("UDM.exe still there", (old / "UDM.exe").exists())
    else:
        for _ in range(20):
            if (base / "started.txt").exists():
                break
            time.sleep(0.5)
        check("new version was started", (base / "started.txt").exists())
        check("nothing left over", not (old.parent / (old.name + ".old-udm")).exists())
    print("ALL PASSED" if not fails else f"FAILED: {fails}")
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
