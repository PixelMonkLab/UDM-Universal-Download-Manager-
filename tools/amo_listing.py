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
Only download content you own or have permission to save."""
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
            print(f"  Mozilla asks to slow down - waiting {wait} s", flush=True)
            time.sleep(wait)
        if r.status_code not in ok:
            raise RuntimeError(f"{method} {path} -> {r.status_code}: {r.text[:1500]}")
        return r.json() if r.content and r.headers.get("content-type", "").startswith("application/json") else {}


def main():
    amo = Amo()
    manifest = json.loads((ROOT / "extension-firefox" / "manifest.json").read_text(encoding="utf-8"))
    guid, version = manifest["browser_specific_settings"]["gecko"]["id"], manifest["version"]
    addon = amo.call("GET", f"/addons/addon/{guid}/")
    print(f"Add-on {guid}: slug={addon.get('slug')} status={addon.get('status')} "
          f"listed version={(addon.get('current_version') or {}).get('version')}", flush=True)
    if "--status" in sys.argv:
        vs = amo.call("GET", f"/addons/addon/{guid}/versions/?filter=all_with_unlisted")
        for v in vs.get("results", [])[:6]:
            print(f"  {v['version']:8} {v.get('channel'):9} file={(v.get('file') or {}).get('status')}")
        return

    # 1. store page texts (done first: a listed version needs a name, summary and category)
    tr = lambda t: {"en-US": t}
    amo.call("PATCH", f"/addons/addon/{guid}/", json={
        "name": tr(NAME), "summary": tr(SUMMARY), "description": tr(DESCRIPTION), "categories": CATEGORIES,
        "slug": SLUG, "default_locale": "en-US", "homepage": tr(REPO_URL), "support_url": tr(REPO_URL + "/issues"),
    })
    print("Store page texts saved", flush=True)
    try:
        amo.call("PATCH", f"/addons/addon/{guid}/eula_policy/", json={"privacy_policy": tr(PRIVACY)})
        print("Privacy policy saved", flush=True)
    except Exception as e:
        print("WARNING privacy policy:", e, flush=True)
    with open(ROOT / "store" / "icon-128.png", "rb") as f:
        amo.call("PATCH", f"/addons/addon/{guid}/", files={"icon": ("icon-128.png", f, "image/png")})
    print("Icon saved", flush=True)
    have = amo.call("GET", f"/addons/addon/{guid}/").get("previews") or []
    for p in have:                      # replace old screenshots
        amo.call("DELETE", f"/addons/addon/{guid}/previews/{p['id']}/")
    for i, (fname, caption) in enumerate(SCREENSHOTS):
        with open(ROOT / "store" / fname, "rb") as f:
            p = amo.call("POST", f"/addons/addon/{guid}/previews/", files={"image": (fname, f, "image/png")})
        amo.call("PATCH", f"/addons/addon/{guid}/previews/{p['id']}/", json={"caption": tr(caption), "position": i})
    print(f"{len(SCREENSHOTS)} screenshots saved", flush=True)

    # 2. upload the package for the public (listed) channel and wait for Mozilla's automatic check
    zip_path = ROOT / "dist-addons" / "UDM-addon-firefox.zip"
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

    # 3. submit the version for review
    v = amo.call("POST", f"/addons/addon/{guid}/versions/", json={
        "upload": up["uuid"], "license": LICENSE,
        "release_notes": tr("Works with UDM 1.1: opens the UDM desktop app window, permanent Firefox install."),
    })
    print(f"Submitted version {v.get('version')} for review (file status: {(v.get('file') or {}).get('status')})")
    print(f"Store page (visible after Mozilla's review): https://addons.mozilla.org/firefox/addon/{SLUG}/")


if __name__ == "__main__":
    main()
