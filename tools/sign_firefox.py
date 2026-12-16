"""
Get the Firefox add-on signed by Mozilla, so it installs PERMANENTLY in normal Firefox.

Used by GitHub Actions on every release. It needs your free addons.mozilla.org API keys, saved as
GitHub secrets AMO_JWT_ISSUER and AMO_JWT_SECRET (see store/STORE_LISTING.md).

    python tools/sign_firefox.py v1.1.0-beta

By default every release is sent to the Firefox Add-ons store (addons.mozilla.org, "listed"):
Mozilla reviews it (usually within a day or two) and then everyone who installed UDM from the store
gets the update automatically. Nothing to download here in that case.

Set AMO_CHANNEL=unlisted to get a "self-distributed" signed file instead. Results in dist-addons/:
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
import urllib.error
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


def amo_send(method: str, path: str, issuer: str, secret: str, body=None, files=None):
    """Send to addons.mozilla.org and return (status, json). Mozilla's own error text is kept, not hidden."""
    url = AMO + path
    headers = {"Authorization": "JWT " + jwt(issuer, secret)}
    if files:                                         # multipart/form-data
        b = uuid.uuid4().hex
        parts = []
        for k, v in (body or {}).items():
            parts.append(f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode())
        for k, (name, blob) in files.items():
            parts.append(f'--{b}\r\nContent-Disposition: form-data; name="{k}"; filename="{name}"\r\n'
                         f'Content-Type: application/zip\r\n\r\n'.encode() + blob + b"\r\n")
        data = b"".join(parts) + f"--{b}--\r\n".encode()
        headers["Content-Type"] = "multipart/form-data; boundary=" + b
    else:
        data = json.dumps(body or {}).encode()
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=300) as r:
            return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        txt = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, {"detail": txt[:800]}


def store_zip(src: Path) -> bytes:
    """The add-on as a zip for the store: the same files, without the self-hosted update_url
    (Mozilla does the updates for store installs and rejects listed versions that carry one)."""
    import io
    import zipfile
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(src.rglob("*")):
            if not f.is_file():
                continue
            rel = f.relative_to(src).as_posix()
            data = f.read_bytes()
            if rel == "manifest.json":
                m = json.loads(data)
                m.get("browser_specific_settings", {}).get("gecko", {}).pop("update_url", None)
                data = json.dumps(m, indent=2, ensure_ascii=False).encode()
            z.writestr(rel, data)
    return buf.getvalue()


def release_notes(version: str) -> str:
    """The newest section of RELEASE_NOTES.md as plain text for the store's "what's new"."""
    import re
    try:
        txt = (ROOT / "RELEASE_NOTES.md").read_text(encoding="utf-8")
    except Exception:
        return f"UDM {version}"
    parts = re.split(r"\n(?=## )", "\n" + txt)
    top = next((p for p in parts if p.strip().startswith("## ")), txt)
    top = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", top).replace("**", "").replace("`", "").strip()
    return top[:3500]


def submit_to_store(addon_id: str, version: str, issuer: str, secret: str):
    """Send this version to the Firefox Add-ons store for review."""
    q = urllib.request.quote(addon_id)
    try:   # already sent (e.g. the release build ran again)?
        v = amo_get(f"/addons/addon/{q}/versions/v{version}/", issuer, secret)
        print(f"Version {version} is already on the store (status: {(v.get('file') or {}).get('status')}). Nothing to do.")
        return
    except Exception:
        pass
    print(f"Sending UDM add-on {version} to the Firefox Add-ons store…", flush=True)
    code, up = amo_send("POST", "/addons/upload/", issuer, secret, body={"channel": "listed"},
                        files={"upload": (f"udm-{version}.zip", store_zip(SRC))})
    if code >= 300:
        sys.exit(f"Mozilla refused the upload (HTTP {code}): {json.dumps(up)[:1500]}")
    uid = up["uuid"]
    for _ in range(90):                                   # Mozilla's automatic check, usually < 1 minute
        if up.get("processed"):
            break
        time.sleep(10)
        up = amo_get(f"/addons/upload/{uid}/", issuer, secret)
    if not up.get("valid"):
        msgs = [f"- {m.get('type')}: {m.get('message')}" for m in (up.get("validation") or {}).get("messages", [])
                if m.get("type") == "error"]
        sys.exit("Mozilla's check found problems:\n" + ("\n".join(msgs[:20]) or json.dumps(up)[:1500]))
    code, v = amo_send("POST", f"/addons/addon/{q}/versions/", issuer, secret,
                       body={"upload": uid, "release_notes": {"en-US": release_notes(version)}})
    if code >= 300:
        sys.exit(f"Mozilla refused the new version (HTTP {code}): {json.dumps(v)[:1500]}")
    print(f"OK: version {version} sent to the store - Mozilla reviews it, then Firefox users get it automatically.")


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
    if os.environ.get("AMO_CHANNEL", "listed").strip().lower() != "unlisted":
        return submit_to_store(addon_id, version, issuer, secret)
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
