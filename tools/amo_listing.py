"""
Publish UDM on the Firefox add-on store (addons.mozilla.org) as a PUBLIC listing, or update that listing.

Run by GitHub Actions ("Firefox store" workflow) with the AMO_JWT_ISSUER / AMO_JWT_SECRET secrets:
    python tools/amo_listing.py              # upload dist-addons/UDM-addon-firefox.zip + store page
    python tools/amo_listing.py --status     # only show the listing / review status

The page texts come from this file; images from store/. Mozilla reviews listed versions before they appear.
"""
from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path

import requests

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sign_firefox import jwt  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
API = "https://addons.mozilla.org/api/v5"
REPO_URL = "https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-"
SLUG = "udm-download-manager"

NAME = "UDM – Universal Download Manager"
SUMMARY = ("Download manager with a Download button for videos, catches streamed videos and speeds up file "
           "downloads. Works with the free UDM app.")
DESCRIPTION = f"""UDM is a free download manager for your browser and computer.

• A <b>Download</b> button right on YouTube, Instagram and Pinterest videos
• Catches streamed ("blob") videos on other websites and joins all the pieces into one MP4
• Takes over your browser downloads for faster, multi-connection downloading with pause and resume, like IDM
• Right-click any link → "Download link with UDM"
• Notifications when downloads start and finish, with Open and Show in folder
• Opens in the sidebar, so your downloads are always in view
• Keyboard shortcuts: Alt+Shift+V opens UDM, Alt+Shift+D downloads the video on the page

<b>Needs the free UDM app</b> on your computer (Windows or Mac), which does the downloading:
{REPO_URL}/releases/latest

Privacy: UDM collects nothing. The add-on only talks to the UDM app on your own computer (127.0.0.1).
Only download content you own or have permission to save. UDM does not break DRM or other copy protection.
Terms of use: https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/blob/main/TERMS.md"""
PRIVACY = """UDM collects no data. It has no accounts, no analytics and no ads.

The add-on only talks to the UDM app running on your own computer (http://127.0.0.1:5757). Links you choose to
download, and the cookies of that website when needed for a download, are sent only to that app on your own
computer and never to anyone else.

Full policy: """ + REPO_URL + "/blob/main/PRIVACY.md"
CATEGORIES = ["download-management"]
LICENSE = "all-rights-reserved"
SCREENSHOTS = [("screenshot-desktop-app.png", "The UDM app: download manager with multi-connection downloads"),
               ("screenshot-2-button-and-side-panel.png", "Download button on video pages, and UDM in the sidebar"),
               ("screenshot-3-video-downloader.png", "Video downloader: quality, audio only, trim and more"),
               ("screenshot-4-welcome.png", "Getting started")]


class Throttled(Exception):
    pass


class Amo:
    def __init__(self):
        self.iss = "".join(os.environ.get("AMO_JWT_ISSUER", "").split())
        self.sec = "".join(os.environ.get("AMO_JWT_SECRET", "").split())
        if not (self.iss and self.sec):
            sys.exit("AMO_JWT_ISSUER / AMO_JWT_SECRET are not set")

    def call(self, method, path, ok=(200, 201, 202, 204), **kw):
        import re
        for _ in range(8):
            for v in (kw.get("files") or {}).values():      # rewind files when sending again
                v[1].seek(0)
            r = requests.request(method, API + path, headers={"Authorization": "JWT " + jwt(self.iss, self.sec)},
                                 timeout=180, **kw)
            if r.status_code != 429:                         # Mozilla's rate limit: wait as long as it says
                break
            wait = int((re.search(r"(\d+) second", r.text) or [0, 60])[1]) + 3
            if wait > 240:
                later = f"{round(wait / 3600)} hour(s)" if wait >= 3600 else f"{wait // 60} minutes"
                raise Throttled(f"Mozilla's limit for this step is reached - try again in about {later}")
            print(f"  Mozilla asks to slow down - waiting {wait} s", flush=True)
            time.sleep(wait)
        if r.status_code not in ok:
            raise RuntimeError(f"{method} {path} -> {r.status_code}: {r.text[:1500]}")
        return r.json() if r.content and r.headers.get("content-type", "").startswith("application/json") else {}


def main():
    amo = Amo()
    manifest = json.loads((ROOT / "extension-firefox" / "manifest.json").read_text(encoding="utf-8"))
    guid = manifest["browser_specific_settings"]["gecko"]["id"]
    # the store copy is numbered X.Y.Z.1: the self-distributed (GitHub) copy already uses X.Y.Z, and Mozilla
    # allows each number once. X.Y.Z.1 is just above it, and the next release (X.Y.Z+1) is above both.
    version = manifest["version"] + ".1"
    addon = amo.call("GET", f"/addons/addon/{guid}/?lang=en-US")
    print(f"Add-on {guid}: slug={addon.get('slug')} status={addon.get('status')} "
          f"listed version={(addon.get('current_version') or {}).get('version')}", flush=True)
    versions = amo.call("GET", f"/addons/addon/{guid}/versions/?filter=all_with_unlisted").get("results", [])
    for v in versions[:6]:
        print(f"  {v['version']:8} {v.get('channel'):9} file={(v.get('file') or {}).get('status')}")
    if "--status" in sys.argv:
        return
    tr = lambda t: {"en-US": t}
    skipped = []

    def step(name, fn):
        try:
            fn()
            print(name, "- done", flush=True)
        except Throttled as e:
            skipped.append(name)
            print(f"SKIPPED {name}: {e}", flush=True)

    # 1. texts (needed before a listed version can be submitted) - only if not saved yet
    name = addon.get("name")
    name = name.get("en-US") if isinstance(name, dict) else name
    if name != NAME or not addon.get("categories"):
        step("Store page texts", lambda: amo.call("PATCH", f"/addons/addon/{guid}/", json={
            "name": tr(NAME), "summary": tr(SUMMARY), "description": tr(DESCRIPTION), "categories": CATEGORIES,
            "slug": SLUG, "default_locale": "en-US", "homepage": tr(REPO_URL),
            "support_url": tr(REPO_URL + "/issues")}))
    else:
        print("Store page texts - already saved")

    # 2. the add-on itself, for the public listing (skipped if this version was already submitted)
    if any(v["version"] == version and v.get("channel") == "listed" for v in versions):
        print(f"Version {version} is already submitted for the store")
    elif any(v["version"] == version for v in versions):
        sys.exit(f"Version {version} is already used. Raise the add-on version in "
                 "extension-chrome/manifest.json (with a new release) and run this again.")
    else:
        import zipfile
        src = ROOT / "dist-addons" / "UDM-addon-firefox.zip"
        zip_path = ROOT / "dist-addons" / "UDM-addon-firefox-store.zip"
        with zipfile.ZipFile(src) as zin, zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zout:
            for item in zin.infolist():
                data = zin.read(item.filename)
                if item.filename == "manifest.json":
                    m = json.loads(data)
                    m["version"] = version
                    data = json.dumps(m, indent=2, ensure_ascii=False).encode()
                zout.writestr(item, data)
        with open(zip_path, "rb") as f:
            up = amo.call("POST", "/addons/upload/", files={"upload": (zip_path.name, f, "application/zip")},
                          data={"channel": "listed"})
        for _ in range(120):
            if up.get("processed"):
                break
            time.sleep(5)
            up = amo.call("GET", f"/addons/upload/{up['uuid']}/")
        if not up.get("valid"):
            sys.exit("Mozilla's check failed: " + json.dumps(up.get("validation"), indent=1)[:4000])
        print(f"Package {version} passed Mozilla's check", flush=True)
        v = amo.call("POST", f"/addons/addon/{guid}/versions/", json={
            "upload": up["uuid"], "license": LICENSE,
            "release_notes": tr("Works with UDM 1.1: opens the UDM desktop app window, permanent Firefox install.")})
        print(f"SUBMITTED version {v.get('version')} for Mozilla's review "
              f"(file status: {(v.get('file') or {}).get('status')})", flush=True)

    # 3. extras - each one skipped (not waited for) when Mozilla's limits are reached; run again later
    step("Privacy policy", lambda: amo.call("PATCH", f"/addons/addon/{guid}/eula_policy/",
                                            json={"privacy_policy": tr(PRIVACY)}))
    if not addon.get("icons") or "default" in json.dumps(addon.get("icons")):
        def icon():
            with open(ROOT / "store" / "icon-128.png", "rb") as f:
                amo.call("PATCH", f"/addons/addon/{guid}/", files={"icon": ("icon-128.png", f, "image/png")})
        step("Icon", icon)
    previews = sorted(addon.get("previews") or [], key=lambda p: p.get("position") or 0)
    for i, (fname, caption) in enumerate(SCREENSHOTS):
        if i < len(previews):                      # already uploaded: only make sure it has its caption
            p = previews[i]
            if not (p.get("caption") or ""):
                step(f"Caption {i + 1}", lambda p=p, c=caption, i=i: amo.call(
                    "PATCH", f"/addons/addon/{guid}/previews/{p['id']}/", json={"caption": tr(c), "position": i}))
            continue

        def shot(fname=fname, caption=caption, i=i):
            with open(ROOT / "store" / fname, "rb") as f:
                p = amo.call("POST", f"/addons/addon/{guid}/previews/", files={"image": (fname, f, "image/png")})
            amo.call("PATCH", f"/addons/addon/{guid}/previews/{p['id']}/", json={"caption": tr(caption), "position": i})
        step(f"Screenshot {i + 1}", shot)
        if skipped and skipped[-1].startswith("Screenshot"):
            break                                  # the limit applies to all screenshots

    print(f"Store page (visible after Mozilla's review): https://addons.mozilla.org/firefox/addon/{SLUG}/")
    if skipped:
        print("::warning::Not done yet because of Mozilla's limits (run 'Firefox store' again later): " + ", ".join(skipped))


if __name__ == "__main__":
    main()
