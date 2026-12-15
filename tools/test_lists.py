"""Local test of playlist / Pinterest board downloads (no internet needed):
a pretend board with picture pins and a video pin, served from this computer."""
import http.server, json, os, sys, tempfile, threading, time
from pathlib import Path

tmp = Path(tempfile.mkdtemp())
os.environ["HOME"] = str(tmp)              # keep UDM's settings/downloads out of the real home
os.environ.setdefault("APPDATA", str(tmp))
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

# test files: 3 pictures + 1 short video
srv = tmp / "srv"; srv.mkdir()
from PIL import Image
for i, c in enumerate(["red", "green", "blue"]):
    Image.new("RGB", (1128, 1729), c).save(srv / f"pic{i}.jpg", quality=80)
import imageio_ffmpeg, subprocess
subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(), "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=320x240:rate=25",
                "-t", "2", "-pix_fmt", "yuv420p", str(srv / "clip.mp4")], check=True)
os.chdir(srv)
httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), http.server.SimpleHTTPRequestHandler)
threading.Thread(target=httpd.serve_forever, daemon=True).start()
base = f"http://127.0.0.1:{httpd.server_address[1]}"

import app
app.get_settings()  # creates defaults
s = app.get_settings(); s["download_dir"] = str(tmp / "Downloads"); app.save_json(app.SETTINGS_FILE, s)

# 1) describe_list on a Pinterest-like board (what yt-dlp returns without reading each pin)
raw = {"_type": "playlist", "title": "My Board: Ideas", "entries": [
    {"id": "p1", "title": "", "formats": [], "thumbnails": [{"url": f"{base}/small.jpg", "width": 236, "height": 300},
                                                       {"url": f"{base}/pic0.jpg", "width": 1128, "height": 1729}],
     "webpage_url": "https://www.pinterest.com/pin/p1/"},
    {"id": "p2", "title": "Green idea", "formats": [], "thumbnails": [{"url": f"{base}/pic1.jpg", "width": 1128, "height": 1729}],
     "webpage_url": "https://www.pinterest.com/pin/p2/"},
    {"id": "p3", "title": "Green idea", "formats": [], "thumbnails": [{"url": f"{base}/pic2.jpg", "width": 1128, "height": 1729}],
     "webpage_url": "https://www.pinterest.com/pin/p3/"},
    {"id": "v1", "title": "A video pin", "duration": 2.0, "formats": [{"url": f"{base}/clip.mp4"}],
     "webpage_url": f"{base}/clip.mp4"},
]}
lst = app.describe_list(raw, "https://www.pinterest.com/me/my-board/")
print(json.dumps({k: v for k, v in lst.items() if k != "items"}))
for it in lst["items"]:
    print("  ", it["n"], it["type"], repr(it["title"]), it["url"].rsplit("/", 1)[-1], it.get("size"))
assert lst["kind"] == "board" and lst["count"] == 4 and lst["pictures"] == 3 and lst["videos"] == 1
assert lst["items"][0]["url"].endswith("pic0.jpg"), "picture pins must use the full-size original"

# 2) download them all through the API
c = app.app.test_client()
H = {"X-VideoGrab": "1"}
r = c.post("/api/download-list", json={"title": lst["title"], "kind": lst["kind"], "items": lst["items"],
                                       "mode": "video", "quality": "best"}, headers=H, environ_base={"REMOTE_ADDR": "127.0.0.1"}, base_url="http://127.0.0.1:5757")
print(r.status_code, r.get_json())
assert r.status_code == 200
ids = r.get_json()["job_ids"]
folder = Path(r.get_json()["folder"])
for _ in range(120):
    st = [app.JOBS[i]["status"] for i in ids]
    if all(x in ("done", "error", "cancelled") for x in st):
        break
    time.sleep(0.5)
for i in ids:
    j = app.JOBS[i]
    print("  job", j["status"], j.get("kind"), j.get("error"), j.get("file"))
files = sorted(p.name for p in folder.iterdir())
print("folder:", folder.name, files)
assert folder.name == "My Board_ Ideas"
assert all(app.JOBS[i]["status"] == "done" for i in ids), "every item must finish"
assert len([f for f in files if f.endswith(".jpg")]) == 3 and any(f.endswith(".mp4") for f in files)
assert len(set(files)) == len(files)  # two pins with the same title must not overwrite each other
print("OK board: 3 full-size pictures + 1 video in their own folder")

# 3) a numbered playlist
raw2 = {"_type": "playlist", "title": "Clips", "entries": [
    {"_type": "url", "id": "a", "title": "First clip", "url": f"{base}/clip.mp4", "duration": 2},
    {"_type": "url", "id": "b", "title": "Second clip", "url": f"{base}/clip.mp4", "duration": 2}]}
l2 = app.describe_list(raw2, "https://www.youtube.com/playlist?list=PLx")
r = c.post("/api/download-list", json={"title": l2["title"], "kind": l2["kind"], "items": l2["items"],
                                       "mode": "video", "quality": "best", "numbered": True}, headers=H,
           environ_base={"REMOTE_ADDR": "127.0.0.1"}, base_url="http://127.0.0.1:5757")
ids = r.get_json()["job_ids"]; folder = Path(r.get_json()["folder"])
for _ in range(120):
    if all(app.JOBS[i]["status"] in ("done", "error") for i in ids): break
    time.sleep(0.5)
files = sorted(p.name for p in folder.iterdir())
print("playlist folder:", files)
assert files[0].startswith("01 - First clip") and files[1].startswith("02 - Second clip"), files
print("OK playlist: numbered in order")
print("youtube_playlist_url:", app.youtube_playlist_url("https://www.youtube.com/watch?v=Iu4ja4yVgzs&list=PLBB231211A4F62143"),
      app.youtube_playlist_url("https://www.youtube.com/watch?v=x&list=RDx123456789"))
