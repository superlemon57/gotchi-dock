#!/usr/bin/env bash
# Installs an APK on the connected emulator, opens it, and fails if it stops.
#   bash tools/start-test.sh app.apk
set -euo pipefail
apk=$1 app=io.github.gotchidock
# The display of the Android 17 emulator sometimes crashes and takes Android down with it. Only then,
# and only if the app itself did not crash, start again from the beginning. A full pass is required.
if [ -z "${INNER:-}" ]; then
    for try in 1 2 3 4; do
        if INNER=1 bash "$0" "$apk"; then exit 0; fi
        crashes=$(timeout 20 adb logcat -d -b crash || true)
        if grep -F "Process: $app" <<< "$crashes" >/dev/null; then exit 1; fi
        if ! grep -F "hasReadColorBufferDma" <<< "$crashes" >/dev/null; then exit 1; fi
        echo "the emulator's display crashed, attempt $try"
    done
    exit 1
fi
# A new Android may restart its services after it says it has booted, and forget what was just
# installed. Wait until the same system process has answered for 30 seconds.
last="" same=0
for _ in $(seq 60); do
    now=$(timeout 5 adb shell pidof system_server 2>/dev/null | tr -d '\r' || true)
    if [ -n "$now" ] && [ "$now" = "$last" ] && timeout 10 adb shell pm path android >/dev/null 2>&1; then
        same=$((same + 1))
    else
        [ -z "$last" ] || echo "system process: $last -> $now"
        same=0
    fi
    last=$now
    [ $same -lt 10 ] || break
    sleep 3
done
[ $same -ge 10 ] || { echo "FAILED: Android keeps restarting"; adb logcat -d -b crash | tail -60; exit 1; }
adb uninstall $app >/dev/null 2>&1 || true
adb install --no-incremental "$apk"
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
