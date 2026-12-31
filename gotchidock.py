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
import threading
import time

VERSION = "0.1.4"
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

log = logging.getLogger("gotchidock")


class Closed(Exception):
    """The session is over. The message is for the log."""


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

class Captures:
    """Capture files, addressed by an identifier derived from their name."""

    EXT = (".pcapng", ".pcap")
    CHUNK = 48 * 1024

    def __init__(self, folder):
        self.folder = folder
        self.stamp = None
        self.items = {}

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
            self.items, self.stamp = found, stamp
        return self.items

    def describe(self, ident, name):
        try:
            st = os.lstat(os.path.join(self.folder, name))
        except OSError:
            return None
        return {"id": ident, "name": clean(os.path.splitext(name)[0], 80), "size": st.st_size,
                "ext": os.path.splitext(name)[1],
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


# ---------------------------------------------------------------- logs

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

    COMMANDS = ("reboot", "shutdown", "restart_auto", "restart_manual")

    def __init__(self, captures, face_path, face_lock=None):
        self.captures = Captures(captures)
        self.face_path, self.face_lock = face_path, face_lock or threading.Lock()
        self.view, self.epoch, self.fix = {}, 0, None
        self.events = collections.deque(maxlen=100)
        self.waiting = collections.deque(maxlen=20)
        self.lock = threading.Lock()
        self.last_status = self.last_face = None
        self.next_status = self.next_face = 0

    def run_command(self, name):
        raise NotImplementedError

    def health(self):
        return {}

    def opened(self):
        self.last_status = self.last_face = None
        self.next_status = self.next_face = 0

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
            elif kind == "capture_get":
                out = self.captures.read(msg.get("item"), int(number(msg, "offset", 0, 2 ** 40) or 0))
            elif kind == "capture_delete":
                self.captures.delete(msg.get("item"))
                out = {}
            else:
                return
            ch.send(t="reply", id=rid, ok=True, **out)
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
            self.LOGS = {"pwnagotchi": config["main"]["log"]["path"],
                         "bettercap": next(filter(os.path.exists, BETTERCAP_LOGS), BETTERCAP_LOGS[0])}

        def name(self):
            return pwnagotchi.name()

        def health(self):
            try:
                return {"temp": pwnagotchi.temperature(), "mem": round(pwnagotchi.mem_usage(), 2),
                        "cpu": round(pwnagotchi.cpu_load("gotchidock"), 2),
                        "uptime": int(pwnagotchi.uptime()) // 60 * 60}
            except (OSError, ValueError, TypeError):
                return {}

        def run_command(self, name):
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
