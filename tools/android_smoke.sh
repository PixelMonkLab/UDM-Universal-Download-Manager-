#!/usr/bin/env bash
# Smoke test of the UDM Android app on an emulator: bubble, panel, real download into the Gallery.
set -u
APK=$(ls android/app/build/outputs/apk/debug/app-x86_64-debug*.apk | head -1)
PKG=com.pixelmonklab.udm
mkdir -p shots
pip install -q pillow >/dev/null 2>&1 || true
fail=0
shot() {
  adb exec-out screencap -p > "shots/$1.png"; echo "screenshot $1"
  # what's on screen, as text
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb shell cat /sdcard/ui.xml | grep -o 'text="[^"]\+"' | head -40 | tr '\n' ' '; echo
  # small JPEG copy in the log (artifacts can't always be fetched)
  python3 -c "
import base64,io,sys
from PIL import Image
im=Image.open('shots/$1.png').convert('RGB'); im.thumbnail((360,800))
b=io.BytesIO(); im.save(b,'JPEG',quality=60); print('SHOT64 $1 '+base64.b64encode(b.getvalue()).decode())" || true
}
log() { adb logcat -d -s UDM:* AndroidRuntime:E YoutubeDL:* | tail -n 60; }

adb install -r -g "$APK" || exit 1
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb logcat -c

echo "== 1. Home screen + floating bubble"
adb shell am start -n $PKG/.MainActivity --ez udm_bubble true
sleep 12
shot 01-home
adb shell input keyevent KEYCODE_HOME
sleep 3
shot 02-bubble-over-home
if adb shell dumpsys window windows | grep -q "$PKG.*TYPE_APPLICATION_OVERLAY\|ty=APPLICATION_OVERLAY"; then
  echo "OK bubble window is showing"
else
  adb shell dumpsys window | grep -i -A2 "$PKG" | head -20
  echo "CHECK bubble window not found in dumpsys (see screenshot)"
fi

echo "== 2. Panel + real download of a file (auto-picks a quality)"
URL="https://www.w3schools.com/html/mov_bbb.mp4"
adb shell am start -n $PKG/.PanelActivity --es udm_url "$URL" --ez udm_auto true
sleep 6
shot 03-panel
ok=0
for i in $(seq 1 60); do
  if adb shell content query --uri content://media/external/video/media --projection _display_name:relative_path 2>/dev/null | grep -q "UDM"; then ok=1; break; fi
  sleep 5
done
adb shell content query --uri content://media/external/video/media --projection _display_name:relative_path:_size
if [ $ok = 1 ]; then echo "OK file downloaded into Movies/UDM"; else echo "FAIL file never appeared"; fail=1; log; fi
adb shell am start -n $PKG/.MainActivity
sleep 4
shot 04-finished-list

echo "== 3. Video site info (warning only: sites may block cloud machines)"
adb shell am start -n $PKG/.PanelActivity --es udm_url "https://vimeo.com/76979871"
sleep 45
shot 05-panel-vimeo
log | grep -i -E "error|exception" | head -20 || true

echo "== 4. Big file: several connections, pause, resume"
BIG="https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/1080/Big_Buck_Bunny_1080_10s_30MB.mp4"
adb shell am start -n $PKG/.MainActivity --es udm_file "$BIG"
ok=0
for i in $(seq 1 60); do
  if adb shell content query --uri content://media/external/video/media --projection _display_name 2>/dev/null | grep -q "Big_Buck_Bunny_1080"; then ok=1; break; fi
  sleep 3
done
size=$(adb shell content query --uri content://media/external/video/media --projection _display_name:_size | grep Big_Buck | grep -o "_size=[0-9]*" | cut -d= -f2)
echo "size=$size"
[ $ok = 1 ] && [ "${size:-0}" -gt 30000000 ] && echo "OK 30 MB file complete" || { echo "FAIL big file"; fail=1; }

echo "== 4b. Pause, resume and check every byte (UDM's test server, 120 MB, sent slowly)"
head -c 120000000 /dev/urandom > /tmp/big.bin
want=$(sha256sum /tmp/big.bin | cut -d' ' -f1)
python3 tools/test_file_server.py /tmp/big.bin &
SRV=$!
sleep 2
done_bytes() { adb shell run-as $PKG cat files/jobs.json > /tmp/jobs.json; python3 -c "import json,sys;print(([j.get('doneBytes',0) for j in json.load(open('/tmp/jobs.json')) if j['url'].endswith(sys.argv[1])] or [0])[0])" "$1"; }
adb shell am start -n $PKG/.MainActivity --es udm_file "http://10.0.2.2:8765/big.bin"
sleep 6
adb shell am start -n $PKG/.MainActivity --ez udm_pause_all true
sleep 3
shot 06-paused
b1=$(done_bytes big.bin); sleep 5; b1b=$(done_bytes big.bin)
echo "paused at $b1 bytes, 5 s later $b1b"
[ "$b1" -gt 0 ] && [ "$b1" = "$b1b" ] && echo "OK stays paused" || { echo "FAIL not paused"; fail=1; }
adb shell am start -n $PKG/.MainActivity --ez udm_resume_all true
ok=0
for i in $(seq 1 60); do
  if adb shell ls /sdcard/Download/UDM/ 2>/dev/null | grep -q "^big.bin"; then ok=1; break; fi
  sleep 3
done
got=$(adb shell sha256sum /sdcard/Download/UDM/big.bin 2>/dev/null | cut -d' ' -f1)
echo "want $want"; echo "got  $got"
[ $ok = 1 ] && [ "$got" = "$want" ] && echo "OK finished after pause/resume, every byte correct" || { echo "FAIL big.bin after resume"; fail=1; log; }

echo "== 4c. A server that allows only 2 connections (answers 429): UDM slows down and still finishes"
adb shell am start -n $PKG/.MainActivity --es udm_file "http://10.0.2.2:8765/busy.bin"
ok=0
for i in $(seq 1 80); do
  if adb shell ls /sdcard/Download/UDM/ 2>/dev/null | grep -q "^busy.bin\|^big (1).bin\|^big.bin (1)\|big(1)"; then ok=1; break; fi
  st=$(adb shell run-as $PKG cat files/jobs.json | python3 -c "import json,sys;print([j['status'] for j in json.load(sys.stdin) if j['url'].endswith('busy.bin')])")
  case "$st" in *DONE*|*ERROR*) break;; esac
  sleep 3
done
adb shell ls -la /sdcard/Download/UDM/
st=$(adb shell run-as $PKG cat files/jobs.json | python3 -c "import json,sys;print([(j['status'],j.get('error')) for j in json.load(sys.stdin) if j['url'].endswith('busy.bin')])")
echo "busy server job: $st"
case "$st" in *DONE*) echo "OK finished despite 'too many requests'";; *) echo "FAIL busy server"; fail=1;; esac
adb logcat -d -s UDM:I | grep "server busy" | tail -3
kill $SRV 2>/dev/null

echo "== 5. Built-in browser finds the video on a page"
adb shell am start -n $PKG/.MainActivity --es udm_browser "https://www.w3schools.com/html/html5_video.asp"
sleep 20
shot 09-browser
if adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb shell cat /sdcard/ui.xml | grep -q "Download this video"; then
  echo "OK browser offers Download this video"
else
  echo "CHECK browser button not seen"
fi

echo "== 6. Firefox add-on connection (127.0.0.1:5757), app in the background"
adb shell am start -n $PKG/.MainActivity --ez udm_firefox true
sleep 3
adb shell input keyevent KEYCODE_HOME
sleep 3
adb forward tcp:5757 tcp:5757
H='-H X-VideoGrab:1 -H Content-Type:application/json'
echo "ping: $(curl -s -m 5 $H http://127.0.0.1:5757/api/ping)"
code=$(curl -s -o /dev/null -w '%{http_code}' -m 5 http://127.0.0.1:5757/api/ping)
[ "$code" = 403 ] && echo "OK calls without the add-on header are refused" || { echo "FAIL no-header call got $code"; fail=1; }
r=$(curl -s -m 10 $H -d '{"url":"https://www.w3schools.com/html/movie.mp4","filename":"from-firefox.mp4","referer":"https://www.w3schools.com/"}' http://127.0.0.1:5757/api/fetch)
echo "fetch: $r"
jid=$(echo "$r" | python3 -c "import json,sys;print(json.load(sys.stdin).get('job_id',''))")
st=""
for i in $(seq 1 40); do
  p=$(curl -s -m 5 $H http://127.0.0.1:5757/api/progress/$jid); st=$(echo "$p" | python3 -c "import json,sys;print(json.load(sys.stdin).get('status',''))")
  [ "$st" = done ] || [ "$st" = error ] && break; sleep 2
done
echo "progress: $p"
[ "$st" = done ] && echo "OK add-on download finished while UDM was in the background" || { echo "FAIL add-on download: $st"; fail=1; log; }
r=$(curl -s -m 60 $H -d '{"url":"https://www.w3schools.com/html/mov_bbb.mp4"}' http://127.0.0.1:5757/api/info)
echo "info: $r"
echo "$r" | grep -q '"title"' && echo "OK info works" || echo "CHECK info"

echo "== log"
log
exit $fail
