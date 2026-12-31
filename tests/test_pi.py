import hashlib
import json
import os
import shutil
import socket
import tempfile
import threading
import time
import unittest

from phone import Phone, g, make_cert

PNG = bytes.fromhex("89504e470d0a1a0a") + b"\0" * 64


def hexint(s):
    return int("".join(s.split()), 16)


class ScreenPosition(unittest.TestCase):
    class Ui(dict):
        set = dict.__setitem__

    def test_fills_the_stock_plugin_lines(self):
        ui = self.Ui(latitude="-", longitude="-", altitude="-")
        self.assertFalse(g.show_position(ui, None, False))
        shown = g.show_position(ui, {"lat": 48.0, "lon": -2.00004, "alt": 35.04}, False)
        self.assertTrue(shown)
        self.assertEqual(ui, {"latitude": "48.0000 ", "longitude": "-2.0000 ", "altitude": "35.0m "})
        g.show_position(ui, {"lat": 48.0, "lon": 2.0, "alt": None}, shown)
        self.assertEqual(ui["altitude"], "-")
        self.assertFalse(g.show_position(ui, None, shown))
        self.assertEqual(set(ui.values()), {"-"})

    def test_leaves_the_rest_alone(self):
        ui = self.Ui()
        self.assertFalse(g.show_position(ui, {"lat": 48.0, "lon": 2.0, "alt": 1.0}, False))
        self.assertEqual(ui, {})
        other = self.Ui(latitude="1.0000 ", longitude="1.0000 ", altitude="1.0m ")
        g.show_position(other, None, False)
        self.assertEqual(other["latitude"], "1.0000 ")


class Rfc5054(unittest.TestCase):
    N = hexint("""EEAF0AB9 ADB38DD6 9C33F80A FA8FC5E8 60726187 75FF3C0B 9EA2314C 9C256576
        D674DF74 96EA81D3 383B4813 D692C6E0 E0D5D8E2 50B98BE4 8E495C1D 6089DAD1 5DC7D7B4
        6154D6B6 CE8EF4AD 69B15D49 82559B29 7BCF1885 C529F566 660E57EC 68EDBC3C 05726CC0
        2FD4CBF4 976EAA9A FD5138FE 8376435B 9FC61D2F C0EB06E3""")

    def test_appendix_b(self):
        srp = g.Srp(self.N, 2, hashlib.sha1)
        self.assertEqual(srp.k, 0x7556AA045AEF2CDD07ABAF0F665C3E818913186F)
        x = srp.x(b"alice", b"password123", bytes.fromhex("BEB25379D1A8581EB5A727673A2441EE"))
        self.assertEqual(x, 0x94B7555AABE9127CC58CCF4993DB6CF84D16C124)
        a = 0x60975527035CF2AD1989806F0407210BC81EDC04E2762A56AFD529DDDA2D4393
        b = 0xE487CB59D31AC550471E81F00F6928E01DDA08E974A004F49E61F5D105284D20
        v, A = pow(2, x, self.N), pow(2, a, self.N)
        B = srp.B(v, b)
        self.assertTrue(("%X" % B).startswith("BD0C61512C692C0CB6D041FA01BB152D"))
        self.assertEqual(srp.u(A, B), 0xCE38B9593487DA98554ED47D70A7AE5F462EF019)
        want = hexint("""B0DC82BA BCF30674 AE450C02 87745E79 90A3381F 63B387AA F271A10D
            233861E3 59B48220 F7C4693C 9AE12B0A 6F67809F 0876E2D0 13800D6C 41BB59B6 D5979B5C
            00A172B4 A2A5903A 0BDCAF8A 709585EB 2AFAFA8F 3499B200 210DCC1F 10EB3394 3CD67FC8
            8A2F39A4 BE5BEC4E C0A3212D C346D7E4 74B29EDE 8A469FFE CA686E5A""")
        self.assertEqual(srp.server_secret(A, B, v, b), want)
        self.assertEqual(srp.client_secret(A, B, x, a), want)

    def test_group_is_rfc_3072(self):
        self.assertEqual(g.N3072.bit_length(), 3072)
        self.assertEqual(g.N3072 & (1 << 64) - 1, (1 << 64) - 1)
        self.assertEqual(pow(2, g.N3072 - 1, g.N3072), 1)
        self.assertEqual(pow(2, (g.N3072 - 1) // 2 - 1, (g.N3072 - 1) // 2), 1)

    def test_degenerate_values(self):
        srp = g.Srp()
        for bad in (0, srp.n, 2 * srp.n, -1):
            with self.assertRaises(ValueError):
                srp.server_secret(bad, 5, 7, 9)
            with self.assertRaises(ValueError):
                srp.client_secret(5, bad, 7, 9)


class Device(g.DeviceSource):
    def __init__(self, folder):
        self.folder = folder
        face = os.path.join(folder, "face.png")
        with open(face, "wb") as fp:
            fp.write(PNG)
        super().__init__(os.path.join(folder, "handshakes"), face)
        os.mkdir(self.captures.folder)
        self.LOGS = {"pwnagotchi": os.path.join(folder, "p.log")}
        self.code, self.shown, self.ran = None, threading.Event(), []

    def show_code(self, code):
        if code:
            self.code = code
            self.shown.set()
        else:
            self.shown.clear()

    def wait_code(self):
        assert self.shown.wait(10)
        return self.code

    def run_command(self, name):
        self.ran.append(name)

    def capture(self, name):
        path = os.path.join(self.captures.folder, name)
        with open(path, "wb") as fp:
            fp.write(b"x" * 100000)
        self.captured(path)
        return path


class LinkTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.certs = tempfile.mkdtemp()
        cls.pem, cls.other = make_cert(cls.certs), make_cert(cls.certs, "other")

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.certs)

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.phone = self.track(Phone(self.pem))
        self.dev = Device(self.dir)
        self.state = g.State(os.path.join(self.dir, "state", "state.json"))
        self.link = self.boot(self.phone.port)

    def track(self, phone):
        self.addCleanup(phone.srv.close)
        return phone

    def boot(self, port, state=None):
        link = g.Link(state or self.state, self.dev, hosts=["127.0.0.1"], port=port, interfaces=())
        link.MAX_DELAY = link.MAX_DELAY_UNPAIRED = 0.2
        link.start()
        self.addCleanup(link.close)
        return link

    def connect(self):
        token = self.phone.pair(self.dev.wait_code)
        hello = self.phone.accept()
        self.assertEqual(hello["token"], token)
        self.phone.send(t="welcome", v=1)
        return self.phone

    def test_pair_then_reconnect(self):
        self.connect()
        self.assertEqual(os.stat(self.state.path).st_mode & 0o777, 0o600)
        self.assertIsNotNone(self.phone.until("face"))

    def test_wrong_code_then_lock(self):
        for left in (2, 1, 0):
            self.phone.accept()
            self.phone.send(t="pair_request")
            ch = self.phone.until("pair_challenge")
            wrong = "%06d" % ((int(self.dev.wait_code()) + 1) % 10 ** 6)
            self.phone.prove(ch, wrong)
            self.assertEqual(self.phone.recv(), {"t": "error", "code": "bad_code", "left": left})
        self.phone.accept()
        self.phone.send(t="pair_request")
        self.assertEqual(self.phone.recv()["code"], "locked")
        self.assertEqual(self.state.phones, {})

    def test_relay_with_other_certificate_fails(self):
        relay = self.track(Phone(self.other))
        self.link.port = relay.port
        self.phone.srv.close()
        relay.accept()
        relay.send(t="pair_request")
        ch = relay.until("pair_challenge")
        relay.prove(ch, self.dev.wait_code(), cert_hash=self.phone.cert_hash)
        self.assertEqual(relay.recv()["code"], "bad_code")

    def test_slow_handshake_is_cut(self):
        srv = socket.create_server(("127.0.0.1", 0))
        client = socket.create_connection(srv.getsockname())
        peer, _ = srv.accept()
        stop = threading.Event()

        def drip():
            # A TLS record that announces 16 KiB and arrives one byte at a time.
            try:
                peer.sendall(b"\x16\x03\x03\x40\x00")
                while not stop.wait(0.05):
                    peer.sendall(b"\x02")
            except OSError:
                pass
        t = threading.Thread(target=drip)
        t.start()
        old, g.Channel.HANDSHAKE = g.Channel.HANDSHAKE, 0.5
        began = time.monotonic()
        try:
            with self.assertRaises(OSError):
                g.Channel(client)
            self.assertLess(time.monotonic() - began, 3)
        finally:
            g.Channel.HANDSHAKE = old
            stop.set()
            t.join()
            for s in (srv, client, peer):
                s.close()

    def test_full_card_keeps_the_session(self):
        self.assertFalse(g.write_position("/nonexistent/x.pcapng", {
            "time": "2026-01-01T00:00:00Z", "lat": 1, "lon": 2, "alt": None, "acc": 1, "speed": 0}))

    def test_dropping_the_connection_uses_an_attempt(self):
        for _ in range(3):
            self.phone.accept()
            self.phone.send(t="pair_request")
            self.phone.until("pair_challenge")
            self.phone.sock.close()
            self.phone.file.close()
        self.phone.accept()
        self.phone.send(t="pair_request")
        self.assertEqual(self.phone.recv()["code"], "locked")

    def test_unknown_phone_gets_no_token_and_cannot_pair(self):
        self.connect()
        self.link.close()
        fake = self.track(Phone(self.other))
        self.boot(fake.port)
        hello = fake.accept()
        self.assertEqual(set(hello), {"t", "v", "role", "id"})
        fake.send(t="pair_request")
        self.assertEqual(fake.recv()["code"], "pairing_closed")

    def test_revoked_by_the_phone_can_pair_again(self):
        self.phone.pair(self.dev.wait_code)
        self.phone.accept()
        self.phone.send(t="error", code="unknown_device")
        self.assertNotIn("token", self.phone.accept())

    def test_commands_before_welcome_are_refused(self):
        self.phone.accept()
        self.phone.send(t="cmd", id=1, do="reboot")
        self.assertIsNone(self.phone.recv())
        self.assertEqual(self.dev.ran, [])

    def test_position_reaches_capture(self):
        p = self.connect()
        p.send(t="gps", lat=48.0, lon=2.0, alt=35, acc=4, speed=0, age=100, time="2026-01-01T00:00:00Z")
        self.wait(lambda: self.dev.fix)
        for name in ("a_001122334455.pcapng", "b_001122334455.pcap", "c.pcap.x_001122334455.pcapng"):
            path = self.dev.capture(name)
            with open(os.path.splitext(path)[0] + ".gps.json") as fp:
                d = json.load(fp)
            self.assertEqual((d["Latitude"], d["Longitude"], d["Altitude"]), (48.0, 2.0, 35))
        self.assertEqual(p.until("capture")["item"]["gps"], {"lat": 48.0, "lon": 2.0})

    def test_late_position_is_applied(self):
        p = self.connect()
        path = self.dev.capture("a_001122334455.pcapng")
        gps = os.path.splitext(path)[0] + ".gps.json"
        self.assertFalse(os.path.exists(gps))
        p.send(t="gps", lat=48.0, lon=2.0, age=0, time="2026-01-01T00:00:00Z")
        self.wait(lambda: os.path.exists(gps))

    def test_captures_and_commands(self):
        p = self.connect()
        self.dev.capture("a_001122334455.pcapng")
        os.symlink("/etc/passwd", os.path.join(self.dev.captures.folder, "evil.pcapng"))
        p.send(t="captures", id=1, offset=0)
        page = p.until("reply")
        self.assertEqual(page["total"], 1)
        item = page["items"][0]["id"]
        p.send(t="capture_get", id=2, item=item, offset=96 * 1024)
        self.assertEqual(p.until("reply")["size"], 100000)
        for bad in ("../../etc/passwd", "/etc/passwd", None, [], g.Captures.ident("evil.pcapng")):
            p.send(t="capture_get", id=3, item=bad, offset=0)
            self.assertEqual(p.until("reply")["ok"], False)
        p.send(t="cmd", id=4, do="rm -rf /")
        self.assertEqual(p.until("reply")["code"], "bad_request")
        p.send(t="cmd", id=5, do="reboot")
        self.assertTrue(p.until("reply")["ok"])
        p.send(t="capture_delete", id=6, item=item)
        self.assertTrue(p.until("reply")["ok"])
        self.assertEqual(self.dev.ran, ["reboot"])

    def test_hostile_lines_close_the_session(self):
        for bad in (b"[" * 5000 + b"\n", b'{"t":1}\n', b"\xff\xfe\n", b"x" * 40000,
                    b'{"t":"gps","lat":NaN}\n'):
            p = self.phone
            p.pair(self.dev.wait_code) if not self.state.phones else None
            p.accept()
            p.send(t="welcome", v=1)
            p.sock.sendall(bad)
            while p.recv():
                pass

    def test_log_stream_and_resume(self):
        log = self.dev.LOGS["pwnagotchi"]
        with open(log, "w") as fp:
            fp.write("one\ntwo \x1b[31mred\x1b[0m\n")
        p = self.connect()
        p.send(t="log_open", src="pwnagotchi", cursor=None)
        got = p.until("log")
        self.assertEqual(got["lines"], ["one", "two red"])
        p.send(t="log_close")
        with open(log, "a") as fp:
            fp.write("three\n")
        p.send(t="log_open", src="pwnagotchi", cursor=got["cursor"])
        again = p.until("log")
        self.assertEqual((again["lines"], again["gap"]), (["three"], False))
        for src in ("/etc/passwd", ["x"], None):
            p.send(t="log_open", src=src)
        p.send(t="ping")
        self.assertIsNotNone(p.until("pong"))

    @staticmethod
    def wait(test):
        end = time.monotonic() + 5
        while not test():
            assert time.monotonic() < end, "timed out"
            time.sleep(0.02)


class Units(unittest.TestCase):
    def test_fix_validation(self):
        ok = {"lat": 1, "lon": 2, "age": 0, "time": "2026-01-01T00:00:00.123+01:00"}
        self.assertIsNotNone(g.parse_fix(ok))
        for change in ({"lat": 0, "lon": 0}, {"lat": 91}, {"lat": True}, {"lat": "1"}, {"age": 31000},
                       {"age": -1}, {"age": None}, {"time": "x"}, {"time": None}, {"lon": 1e400}):
            self.assertIsNone(g.parse_fix({**ok, **change}), change)

    def test_tail_rotation_truncation_and_loss(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "x.log")
            with open(path, "w") as fp:
                fp.write("a\nb\n")
            t = g.FileTail(path, None)
            self.assertEqual(t.poll()[0], ["a", "b"])
            with open(path, "a") as fp:
                fp.write("last\n")
            os.rename(path, path + ".1")
            with open(path, "w") as fp:
                fp.write("new\n")
            seen = [x for _ in range(4) for x in t.poll()[0]]
            self.assertEqual(seen, ["last", "new"])
            with open(path, "w"):
                pass
            with open(path, "a") as fp:
                fp.write("z\n")
            self.assertEqual(t.poll()[0], ["z"])
            self.assertTrue(t.gap)
            with open(path, "a") as fp:
                fp.writelines("line %d\n" % i for i in range(100000))
            count, lost = 0, 0
            for _ in range(100):
                lines, n = t.poll()
                count, lost = count + len(lines), lost + n
            self.assertGreater(lost, 0)
            self.assertAlmostEqual(count + lost, 100000, delta=1)
            stale = g.FileTail(path, "1:5")
            self.assertTrue(stale.gap)
            t.close()
            stale.close()

    def test_gateway(self):
        with tempfile.TemporaryDirectory() as d:
            with open(d + "/route", "w") as fp:
                fp.write("Iface Destination Gateway Flags\nusb0 00000000 010200C0 0003\n")
            with open(d + "/arp", "w") as fp:
                fp.write("IP HW Flags MAC Mask Device\n198.51.100.7 0x1 0x2 02:00:00:00:00:01 * bnep0\n")
            self.assertEqual(g.gateway("usb0", d), "192.0.2.1")
            self.assertEqual(g.gateway("bnep0", d), "198.51.100.7")
            self.assertIsNone(g.gateway("wlan0", d))

    def test_boot_progress(self):
        units = [{"Id": u, "ActiveState": "active", "SubState": "running"} for u in g.BootSource.UNITS]
        self.assertEqual(g.BootSource.progress({"NInstalledJobs": "90", "NJobs": "0"}, units)["phase"], "ready")
        units[0].update(ActiveState="activating", SubState="auto-restart")
        p = g.BootSource.progress({"NInstalledJobs": "90", "NJobs": "10"}, units)
        self.assertEqual((p["phase"], p["failed"], p["done"]), ("failed", ["bettercap.service"], 80))

    def test_fuzz_decode(self):
        import random
        rnd = random.Random(1)
        seed = b'{"t":"gps","lat":1.5,"lon":[1,{"a":"b\\"c"}],"x":null}'
        for _ in range(20000):
            b = bytearray(seed)
            for _ in range(rnd.randrange(1, 6)):
                b[rnd.randrange(len(b))] = rnd.randrange(256)
            try:
                g.parse_fix(g.decode(bytes(b)))
            except ValueError:
                pass


if __name__ == "__main__":
    unittest.main()
