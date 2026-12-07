#!/usr/bin/env bash
# Smoke test of the UDM Android app on an emulator: bubble, panel, real download into the Gallery.
set -u
APK=$(ls android/app/build/outputs/apk/debug/app-x86_64-debug*.apk | head -1)
PKG=com.pixelmonklab.udm
mkdir -p shots
fail=0
shot() { adb exec-out screencap -p > "shots/$1.png"; echo "screenshot $1"; }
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

echo "== log"
log
exit $fail
