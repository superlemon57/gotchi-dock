"""A pretend pwnagotchi, for working on the app without a Pi.

    python3 tools/fake-gotchi/fake_gotchi.py --host 192.0.2.10

Runs the real link code from gotchidock.py with made-up data. The pairing code is printed here.
Scenarios are options; see --help.
"""
import argparse
import hashlib
import html
import http.server
import itertools
import logging
import os
import random
import re
import secrets
import shutil
import socket
import struct
import sys
import tempfile
import threading
import time
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(os.path.dirname(HERE)))
import gotchidock as g  # noqa: E402

MOODS = {"awake": "(◕‿‿◕)", "happy": "(•‿‿•)", "excited": "(ᵔ◡◡ᵔ)", "bored": "(-__-)",
         "sleep": "(⇀‿‿↼)", "sad": "(╥☁╥ )"}
NAMES = ["ExampleNet", "TestLab", "Guest 5G", "Café <b>x</b>", "\u202eoverride", "x" * 32]

# (SSID, build an RSN/WPA security element, privacy bit) for each kind the app shows.
KINDS = [
    (b"HomeNet", lambda: _rsn_ie(False), True),                                # secure
    (b"CoffeeShop", lambda: b"", False),                                       # open
    (b"Campus WPA2-Enterprise", lambda: _rsn_ie(True), True),                  # enterprise
    (b"Pixel_Hotspot", lambda: _rsn_ie(False), True),                          # hotspot
    (b"", lambda: _rsn_ie(False), True),                                       # hidden
]


def _rsn_ie(enterprise):
    """A minimal RSN element: CCMP with a PSK or 802.1X AKM."""
    akm = b"\x00\x0f\xac" + bytes((1 if enterprise else 2,))
    body = (b"\x01\x00" + b"\x00\x0f\xac\x04" + b"\x01\x00" + b"\x00\x0f\xac\x04"
            + b"\x01\x00" + akm + b"\x00\x00")
    return bytes((48, len(body))) + body


def beacon_pcapng(ssid, channel, bssid, rsn, privacy):
    """One beacon, framed as a bettercap-style pcapng with no radio metadata."""
    header = bytearray(24)
    header[0] = 0x80
    header[4:10] = b"\xff" * 6
    header[10:16] = bssid
    header[16:22] = bssid
    fixed = b"\x00" * 8 + struct.pack("<HH", 100, 0x0411 if privacy else 0x0401)
    tags = bytes((0, len(ssid))) + ssid + bytes((3, 1, channel)) + rsn
    pkt = bytes(header) + fixed + tags
    pad = (-len(pkt)) % 4
    epb_len = 32 + len(pkt) + pad
    shb = struct.pack("<IIIHHqI", 0x0a0d0d0a, 28, 0x1a2b3c4d, 1, 0, -1, 28)
    idb = struct.pack("<IIHHII", 1, 20, 105, 0, 65535, 20)
    epb = struct.pack("<IIIIIII", 6, epb_len, 0, 0, 0, len(pkt), len(pkt)) + pkt + b"\0" * pad + struct.pack("<I", epb_len)
    return shb + idb + epb


class FakeRogue:
    """The protocol without a radio: no bettercap is contacted."""

    APS = [
        ("LabNet", "001122334455", 6, -48, 2, True, True),
        ("Guest", "66778899aabb", 11, -71, 0, False, False),
    ]

    def __init__(self, captures):
        self.captures = captures
        self.active, self.item, self.encrypted = False, None, False
        self.portal = False
        self.channels = []
        self.aps = [
            {"id": hashlib.sha256(mac.encode()).hexdigest()[:16], "name": name, "channel": channel,
             "rssi": rssi, "clients": clients, "secure": secure, "handshake": handshake}
            for name, mac, channel, rssi, clients, secure, handshake in self.APS
        ]

    def _check_item(self, item, required):
        if item is None and not required:
            return
        if not isinstance(item, str) or not re.fullmatch(r"[0-9a-f]{16}", item):
            raise g.RogueError("bad_request")

    def status(self, item=None):
        self._check_item(item, False)
        target = None
        if isinstance(item, str) and item in self.captures.scan():
            target = {"visible": True, "rssi": -52, "channel": 6, "clients": 2, "handshake": True}
        return {"active": self.active, "item": self.item, "available": True,
                "encrypted": self.active and self.encrypted,
                "portal": self.active and self.portal, "portal_available": True,
                "channels": list(self.channels), "target": target}

    def _capture(self, item, confirm):
        if confirm is not True or not isinstance(item, str) or not re.fullmatch(r"[0-9a-f]{16}", item):
            raise g.RogueError("bad_request")
        if item not in self.captures.scan():
            raise g.RogueError("not_found")
        if self.active:
            raise g.RogueError("busy")

    def start(self, item, confirm=False, encrypted=False, portal=False):
        if not isinstance(encrypted, bool) or not isinstance(portal, bool):
            raise g.RogueError("bad_request")
        self._capture(item, confirm)
        self.active, self.item, self.encrypted, self.portal = True, item, encrypted, portal
        return self.status(item)

    def attack(self, item, action, confirm=False):
        self._capture(item, confirm)
        if action not in ("deauth", "assoc"):
            raise g.RogueError("bad_request")
        return self.status()

    def stop(self):
        self.active, self.item, self.encrypted, self.portal = False, None, False, False
        return self.status()

    def scan(self):
        return {"available": True, "running": True, "channels": list(self.channels), "aps": list(self.aps)}

    def channel(self, channel):
        if isinstance(channel, bool) or not isinstance(channel, int) or channel < 0 or channel > 253:
            raise g.RogueError("bad_request")
        if channel and g.channel_freq(channel) == 0:
            raise g.RogueError("bad_request")
        if self.active:
            raise g.RogueError("busy")
        self.channels = [] if channel == 0 else [channel]
        return self.scan()

    def released(self):
        self.stop()


class FakeSource(g.DeviceSource):
    def __init__(self, folder, args):
        self.args, self.folder = args, folder
        super().__init__(os.path.join(folder, "handshakes"), os.path.join(folder, "face.png"))
        self.rogue = FakeRogue(self.captures)
        os.makedirs(self.captures.folder)
        self.LOGS = {"pwnagotchi": os.path.join(folder, "pwnagotchi.log"),
                     "bettercap": os.path.join(folder, "bettercap.log")}
        self.reboot, self.pace = threading.Event(), args.every
        for _ in range(args.captures):
            self.new_capture()
        self.mood("awake")

    def name(self):
        return "testgotchi"

    def health(self):
        return {"temp": 47, "mem": 0.41, "cpu": 0.2, "uptime": int(time.monotonic()) // 60 * 60}

    def show_code(self, code):
        if code:
            print("PAIRING CODE", code, flush=True)

    def run_command(self, name):
        print("COMMAND", name, flush=True)
        if name != "passive":
            self.reboot.set()

    # A made-up set of plugins so the app's plugin screen has something to show.
    _plugins = {"grid": True, "gps_listener": True, "memtemp": False, "webgpsmap": False,
                "bt-tether": True}

    def list_plugins(self):
        return {"plugins": [{"name": n, "enabled": e, "running": e}
                            for n, e in sorted(self._plugins.items())]}

    def toggle_plugin(self, name, enabled):
        if name not in self._plugins or not isinstance(enabled, bool):
            raise g.RogueError("bad_request")
        self._plugins[name] = enabled
        print("PLUGIN", name, "on" if enabled else "off", flush=True)
        self.reboot.set()
        return self.list_plugins()

    def can_convert(self):
        return True

    def convert_capture(self, ident):
        name = self.captures.scan().get(ident)
        if name is None:
            raise KeyError(ident)
        essid = os.path.splitext(name)[0].rsplit("_", 1)[0].encode().hex() or "00"
        line = "WPA*02*%s*%s*%s*%s*%s*%s*00" % (
            secrets.token_hex(16), secrets.token_hex(6), secrets.token_hex(6),
            essid, secrets.token_hex(32), secrets.token_hex(59))
        print("CONVERT", name, flush=True)
        return {"hashes": line, "count": 1, "truncated": False}

    def set_fix(self, fix):
        super().set_fix(fix)
        print("POSITION lat=%s lon=%s acc=%s" % (fix["lat"], fix["lon"], fix["acc"]), flush=True)

    def mood(self, name):
        shutil.copyfile(os.path.join(HERE, "faces", name + ".png"), self.face_path)
        self.view = {"face": MOODS[name], "text": "Hi, I'm testgotchi.", "channel": "6",
                     "aps": "12 (40)", "session": "3 (27)", "mode": "AUTO"}

    def new_capture(self):
        ssid, security, privacy = random.choice(KINDS)
        bssid = secrets.token_bytes(6)
        label = (ssid.decode().replace(" ", "") or "Hidden")
        name = "%s_%s.pcapng" % (label, bssid.hex())
        path = os.path.join(self.captures.folder, name)
        with open(path, "wb") as fp:
            fp.write(beacon_pcapng(ssid, random.choice([1, 6, 11]), bssid, security(), privacy))
        self.captured(path)
        print("CAPTURE", name, flush=True)

    def write_log(self, rate):
        for n in itertools.count():
            level = random.choices(["INFO", "DEBUG", "WARNING", "ERROR"], [80, 12, 6, 2])[0]
            line = "[%s] [%s] [Thread-1] event %d for %s\n" % (
                time.strftime("%Y-%m-%d %H:%M:%S"), level, n, random.choice(NAMES))
            for path in self.LOGS.values():
                with open(path, "a") as fp:
                    fp.write(line)
            time.sleep(1 / rate)

    def live(self):
        for name in itertools.cycle(MOODS):
            time.sleep(self.pace)
            self.mood(name)
            self.epoch += 1
            if name == "excited":
                self.new_capture()


class FakeBoot(g.BootSource):
    """Same messages as the boot service, on a timer."""

    def __init__(self, args):
        super().__init__()
        self.args, self.began = args, time.monotonic()

    def tail(self, src, cursor):
        return None

    def tick(self, ch):
        now = time.monotonic()
        if now < self.next:
            return
        self.next = now + 1
        part = min(1, (now - self.began) / self.args.boot)
        failed = ["bettercap.service"] if self.args.fail and part > 0.5 else []
        ch.send(t="boot", phase="failed" if failed else "services", done=int(94 * part), total=94,
                running=self.UNITS[min(2, int(part * 3))], failed=failed, uptime=int(now - self.began))
        ch.send(t="log", src="system", cursor=None, lost=0, gap=False,
                lines=["[2026-01-01 00:00:%02d] [INFO] systemd: Started unit %d." % (now % 60, 94 * part)])


class HostileSource(FakeSource):
    """A compromised Pi: valid pairing, then garbage."""

    BAD = [b'{"t":"face","png":"AAAA"}\n', b'{"t":"status","name":{"a":[[[[[[[[[[]]]]]]]]]]}}\n',
           b'{"t":"status","temp":"hot","mem":-5,"aps":[1,2]}\n', b"[" * 9000 + b"\n", b"\xff\xfe\xfd\n",
           b'{"t":"log","lines":[1,null,"' + b"x" * 200000 + b'"]}\n', b"A" * 900000]

    def tick(self, ch):
        ch.out += random.choice(self.BAD)
        time.sleep(0.5)


def web(source, port, password):
    """The parts of pwnagotchi's web interface that the app uses."""
    csrf, cookie = secrets.token_hex(16), secrets.token_hex(16)

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def reply(self, code, body=b"", kind="text/html", **headers):
            self.send_response(code)
            for k, v in {"Content-Type": kind, "Content-Length": len(body), **headers}.items():
                self.send_header(k.replace("_", "-"), str(v))
            self.end_headers()
            self.wfile.write(body)

        def allowed(self):
            import base64
            want = "Basic " + base64.b64encode(("user:" + password).encode()).decode()
            if password and self.headers.get("Authorization") != want:
                self.reply(401, WWW_Authenticate='Basic realm="Unauthorized"')
                return False
            return True

        def do_GET(self):
            if not self.allowed():
                return
            if self.path.startswith("/ui"):
                with open(source.face_path, "rb") as fp:
                    self.reply(200, fp.read(), "image/png")
            elif self.path == "/":
                form = '<form action="/%s" method="POST"><input type="hidden" name="csrf_token" value="%s" /></form>'
                self.reply(200, "".join(form % (a, html.escape(csrf)) for a in
                                        ("shutdown", "reboot", "restart")).encode(),
                           Set_Cookie="session=%s; HttpOnly; Path=/" % cookie)
            else:
                self.reply(404)

        def do_POST(self):
            if not self.allowed():
                return
            size = min(int(self.headers.get("Content-Length") or 0), 4096)
            form = urllib.parse.parse_qs(self.rfile.read(size).decode())
            if form.get("csrf_token") != [csrf] or "session=" + cookie not in self.headers.get("Cookie", ""):
                self.reply(400, b"The CSRF token is missing.")
            elif self.path in ("/shutdown", "/reboot", "/restart"):
                print("WEB COMMAND", self.path, form.get("mode"), flush=True)
                self.reply(200, b"ok")
            else:
                self.reply(404)

    threading.Thread(target=http.server.ThreadingHTTPServer(("", port), Handler).serve_forever,
                     daemon=True).start()


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--host", action="append", default=[], help="phone address; default: tether gateway")
    p.add_argument("--port", type=int, default=g.PORT)
    p.add_argument("--listen", action="store_true", help="let the phone open the connection")
    p.add_argument("--state", default=None, help="keep the pairing in this file")
    p.add_argument("--web", type=int, default=0, help="serve the web interface on this port")
    p.add_argument("--web-password", default="")
    p.add_argument("--boot", type=float, default=0, help="seconds of simulated boot")
    p.add_argument("--fail", action="store_true", help="a service fails during boot")
    p.add_argument("--captures", type=int, default=5)
    p.add_argument("--every", type=float, default=8, help="seconds between moods")
    p.add_argument("--log-rate", type=float, default=2, help="log lines per second")
    p.add_argument("--drop", type=float, default=0, help="cut the link every N seconds")
    p.add_argument("--hostile", action="store_true", help="send invalid data once connected")
    args = p.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    folder = tempfile.mkdtemp(prefix="fake-gotchi-")
    try:
        source = (HostileSource if args.hostile else FakeSource)(folder, args)
        state = g.State(args.state or os.path.join(folder, "state.json"))
        options = {"hosts": args.host, "port": args.port, "listen": args.listen}
        threading.Thread(target=source.write_log, args=(args.log_rate,), daemon=True).start()
        if args.web:
            web(source, args.web, args.web_password)
        while True:
            if args.boot and state.phones:
                time.sleep(args.boot / 4)
                boot = g.Link(state, FakeBoot(args), role="boot", **options)
                boot.start()
                boot.stop.wait(args.boot if not args.fail else 10 ** 6)
                boot.close()
                time.sleep(0.5)
            link = g.Link(state, source, allow_pair=True, **options)
            link.start()
            if args.every:
                threading.Thread(target=source.live, daemon=True).start()
                args.every = 0
            while not source.reboot.wait(args.drop or 1):
                if args.drop and link.connected:
                    print("DROP", flush=True)
                    link.close()
                    link.threads[0].join()
                    link = g.Link(state, source, allow_pair=True, **options)
                    link.start()
            source.reboot.clear()
            time.sleep(1)
            link.close()
            link.threads[0].join()
    except KeyboardInterrupt:
        pass
    finally:
        shutil.rmtree(folder, ignore_errors=True)


if __name__ == "__main__":
    socket.setdefaulttimeout(20)
    main()
