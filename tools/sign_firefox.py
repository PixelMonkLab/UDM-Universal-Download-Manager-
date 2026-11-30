"""
Get the Firefox add-on signed by Mozilla, so it installs PERMANENTLY in normal Firefox.

Used by GitHub Actions on every release. It needs your free addons.mozilla.org API keys, saved as
GitHub secrets AMO_JWT_ISSUER and AMO_JWT_SECRET (see store/STORE_LISTING.md).

    python tools/sign_firefox.py v1.1.0-beta

The add-on is signed as "self-distributed" (unlisted): Mozilla checks it automatically, usually within
minutes, and it is not shown publicly on addons.mozilla.org. Results in dist-addons/:
    UDM-addon-firefox.xpi     the signed add-on (open it in Firefox -> Add)
    firefox-updates.json      lets Firefox update the add-on by itself from the newest release
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "extension-firefox"
OUT = ROOT / "dist-addons"
REPO = "PixelMonkLab/UDM-Universal-Download-Manager-"
AMO = "https://addons.mozilla.org/api/v5"


def jwt(issuer: str, secret: str) -> str:
    """The short-lived login token addons.mozilla.org wants (HS256)."""
    b64 = lambda d: base64.urlsafe_b64encode(json.dumps(d, separators=(",", ":")).encode()).rstrip(b"=")
    now = int(time.time())
    head = b64({"alg": "HS256", "typ": "JWT"}) + b"." + b64({"iss": issuer, "jti": str(uuid.uuid4()),
                                                              "iat": now, "exp": now + 60})
    sig = base64.urlsafe_b64encode(hmac.new(secret.encode(), head, hashlib.sha256).digest()).rstrip(b"=")
    return (head + b"." + sig).decode()


def amo_get(path_or_url: str, issuer: str, secret: str, raw=False):
    url = path_or_url if path_or_url.startswith("http") else AMO + path_or_url
    req = urllib.request.Request(url, headers={"Authorization": "JWT " + jwt(issuer, secret)})
    with urllib.request.urlopen(req, timeout=120) as r:
        data = r.read()
    return data if raw else json.loads(data)


def main():
    tag = sys.argv[1] if len(sys.argv) > 1 else ""
    issuer = "".join(os.environ.get("AMO_JWT_ISSUER", "").split())     # ignore pasted spaces / line breaks
    secret = "".join(os.environ.get("AMO_JWT_SECRET", "").split())
    if not (issuer and secret):
        sys.exit("AMO_JWT_ISSUER / AMO_JWT_SECRET are not set - see store/STORE_LISTING.md")
    import re
    if not issuer.startswith("user:") and secret.startswith("user:"):
        print("The two secrets look swapped - using them the other way round.")
        issuer, secret = secret, issuer
    # safe check of the key format (the secret itself is never printed)
    print(f"JWT issuer looks like user:N:N -> {bool(re.fullmatch(r'user:[0-9]+:[0-9]+', issuer))}; "
          f"secret: {len(secret)} characters, hex -> {bool(re.fullmatch(r'[0-9a-f]+', secret))}", flush=True)
    try:   # ask Mozilla who these keys belong to, to give a clear message if they're wrong
        me = amo_get("/accounts/profile/", issuer, secret)
        print(f"Mozilla account: {me.get('name') or me.get('username')} (id {me.get('id')})", flush=True)
    except Exception as e:
        sys.exit(f"Mozilla didn't accept the API keys ({e}). Generate new credentials at "
                 "https://addons.mozilla.org/developers/addon/api/key/ and paste the JWT issuer into AMO_JWT_ISSUER "
                 "and the JWT secret into AMO_JWT_SECRET (GitHub > Settings > Secrets and variables > Actions).")
    manifest = json.loads((SRC / "manifest.json").read_text(encoding="utf-8"))
    addon_id, version = manifest["browser_specific_settings"]["gecko"]["id"], manifest["version"]
    OUT.mkdir(exist_ok=True)
    xpi = OUT / "UDM-addon-firefox.xpi"
    signed = ROOT / "build" / "firefox-signed"
    shutil.rmtree(signed, ignore_errors=True)

    print(f"Signing UDM add-on {version} ({addon_id}) with Mozilla…", flush=True)
    r = subprocess.run(["npx", "--yes", "web-ext@10", "sign", "--channel", "unlisted", "--source-dir", str(SRC),
                        "--artifacts-dir", str(signed), "--api-key", issuer, "--api-secret", secret,
                        "--approval-timeout", "1800000"], capture_output=True, text=True)
    print(r.stdout[-3000:], r.stderr[-3000:], sep="\n", flush=True)
    files = sorted(signed.glob("*.xpi")) if signed.exists() else []
    if files:
        shutil.copy2(files[-1], xpi)
    else:
        # this version was signed before (e.g. the release build ran again): fetch that signed file
        print("Signing didn't return a file - looking for an already signed", version, flush=True)
        try:
            v = amo_get(f"/addons/addon/{urllib.request.quote(addon_id)}/versions/v{version}/", issuer, secret)
            f = v.get("file") or {}
            if f.get("status") != "public":
                raise RuntimeError(f"version {version} isn't signed yet (status {f.get('status')})")
            xpi.write_bytes(amo_get(f["url"], issuer, secret, raw=True))
        except Exception as e:
            sys.exit(f"Couldn't get a signed add-on: {e}\nIf this version was rejected, raise the add-on version "
                     "in extension-chrome/manifest.json and publish a new release.")

    link = f"https://github.com/{REPO}/releases/download/{tag}/UDM-addon-firefox.xpi" if tag else ""
    updates = {"addons": {addon_id: {"updates": [{"version": version, "update_link": link,
                                                  "update_hash": "sha256:" + hashlib.sha256(xpi.read_bytes()).hexdigest()}]}}}
    (OUT / "firefox-updates.json").write_text(json.dumps(updates, indent=2), encoding="utf-8")
    print(f"OK: {xpi.name} ({xpi.stat().st_size // 1024} KB) + firefox-updates.json -> {link}")


if __name__ == "__main__":
    main()
