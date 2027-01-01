"""A pretend pwnagotchi, for working on the app without a Pi.

    python3 tools/fake-gotchi/fake_gotchi.py --host 192.0.2.10

Runs the real link code from gotchidock.py with made-up data. The pairing code is printed here.
Scenarios are options; see --help.
"""
import argparse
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


class FakeRogue:
    """The protocol without a radio: no bettercap is contacted."""

    def __init__(self, captures):
        self.captures = captures
        self.active, self.item = False, None

    def status(self):
        return {"active": self.active, "item": self.item, "available": True}

    def _capture(self, item, confirm):
        if confirm is not True or not isinstance(item, str) or not re.fullmatch(r"[0-9a-f]{16}", item):
            raise g.RogueError("bad_request")
        if item not in self.captures.scan():
            raise g.RogueError("not_found")
        if self.active:
            raise g.RogueError("busy")

    def start(self, item, confirm=False):
        self._capture(item, confirm)
        self.active, self.item = True, item
        return self.status()

    def attack(self, item, action, confirm=False):
        self._capture(item, confirm)
        if action not in ("deauth", "assoc"):
            raise g.RogueError("bad_request")
        return self.status()

    def stop(self):
        self.active, self.item = False, None
        return self.status()

    def released(self):
        self.active, self.item = False, None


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
        self.reboot.set()

    def set_fix(self, fix):
        super().set_fix(fix)
        print("POSITION lat=%s lon=%s acc=%s" % (fix["lat"], fix["lon"], fix["acc"]), flush=True)

    def mood(self, name):
        shutil.copyfile(os.path.join(HERE, "faces", name + ".png"), self.face_path)
        self.view = {"face": MOODS[name], "text": "Hi, I'm testgotchi.", "channel": "6",
                     "aps": "12 (40)", "session": "3 (27)", "mode": "AUTO"}

    def new_capture(self):
        name = "%s_%s.%s" % (random.choice(NAMES[:3]).replace(" ", ""), secrets.token_hex(6),
                             random.choice(["pcapng", "pcapng", "pcap"]))
        path = os.path.join(self.captures.folder, name)
        with open(path, "wb") as fp:
            fp.write(os.urandom(random.randrange(500, 90000)))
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
