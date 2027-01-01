"""Fails if an APK contains Google services, unknown native code or a permission nobody reviewed.

    python3 tools/check_apk.py app.apk [aapt2]
"""
import glob
import os
import re
import subprocess
import sys
import zipfile

ALLOWED = {
    "ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION", "ACCESS_LOCAL_NETWORK", "ACCESS_NETWORK_STATE",
    "CHANGE_NETWORK_STATE", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_CONNECTED_DEVICE",
    "FOREGROUND_SERVICE_LOCATION", "INTERNET", "POST_NOTIFICATIONS", "USE_BIOMETRIC",
    # Added by WorkManager, which Glance uses to draw the widget.
    "RECEIVE_BOOT_COMPLETED", "WAKE_LOCK",
}
# Part of Compose. Only used below Android 14.
NATIVE = {"libandroidx.graphics.path.so"}
FORBIDDEN = (b"com/google/android/gms", b"com/google/firebase", b"Landroid/webkit/WebView;")

apk = sys.argv[1]
aapt2 = sys.argv[2] if len(sys.argv) > 2 else sorted(glob.glob(os.environ["ANDROID_HOME"] + "/build-tools/*/aapt2"))[-1]
problems = []
with zipfile.ZipFile(apk) as z:
    names = z.namelist()
    code = b"".join(z.read(n) for n in names if re.fullmatch(r"classes\d*\.dex", n))
problems += ["native code: " + n for n in names if n.endswith(".so") and os.path.basename(n) not in NATIVE]
problems += ["found " + w.decode() for w in FORBIDDEN if w in code]
if b"Lio/github/gotchidock/MainActivity;" not in code:
    problems.append("the app's own code is not in there")
dump = subprocess.run([aapt2, "dump", "permissions", apk], check=True, capture_output=True, text=True).stdout
found = set(re.findall(r"uses-permission: name='android\.permission\.(\w+)'", dump))
problems += ["unexpected permission " + p for p in sorted(found - ALLOWED)]
if "INTERNET" not in found:
    problems.append("permissions could not be read")
print("permissions:", *sorted(found))
print("\n".join(problems) or "ok")
sys.exit(bool(problems))
