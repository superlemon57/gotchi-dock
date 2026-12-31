#!/usr/bin/env bash
# Installs an APK on the connected emulator, opens it, and fails if it stops.
#   bash tools/start-test.sh app.apk
set -euo pipefail
apk=$1 app=io.github.gotchidock
adb uninstall $app >/dev/null 2>&1 || true
# A new Android may restart its services once after it says it has booted.
for try in 1 2 3 4 5 6 7 8; do
    if adb install --no-incremental "$apk"; then break; fi
    [ $try -lt 8 ] || { echo "FAILED: cannot install"; exit 1; }
    sleep 10
done
sleep 5
adb logcat -c
check() {
    if adb logcat -d -b crash | grep -F "$app" >/dev/null || ! adb shell pidof $app >/dev/null; then
        adb logcat -d -b crash | tail -60
        echo "FAILED: $1"
        exit 1
    fi
    echo "ok: $1"
}
tap() { # taps the first element whose text matches
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null
    local at
    at=$(adb shell cat /sdcard/ui.xml | python3 -c '
import re, sys
m = re.search(r"text=\"%s\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]" % re.escape(sys.argv[1]), sys.stdin.read())
print("%d %d" % ((int(m[1]) + int(m[3])) // 2, (int(m[2]) + int(m[4])) // 2) if m else "")' "$1")
    [ -n "$at" ] || { echo "FAILED: \"$1\" is not on screen"; adb shell cat /sdcard/ui.xml; exit 1; }
    adb shell input tap $at
}
adb shell am start -W -n $app/.MainActivity
sleep 6
check "opens"
# Does not exist before Android 13.
adb shell pm grant $app android.permission.POST_NOTIFICATIONS 2>/dev/null || true
tap "USB cable" # starts the service: Keystore key, TLS and listening
sleep 6
check "link service starts"
adb shell dumpsys activity services $app | grep -F "isForeground=true" >/dev/null || { echo "FAILED: service not in foreground"; exit 1; }
adb shell am force-stop $app
adb shell am start -W -n $app/.MainActivity
sleep 5
check "opens again with stored settings"
adb exec-out screencap -p > start.png
