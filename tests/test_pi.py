import base64
import hashlib
import http.server
import json
import os
import shutil
import socket
import struct
import tempfile
import threading
import time
import unittest

from phone import Phone, g, make_cert

PNG = bytes.fromhex("89504e470d0a1a0a") + b"\0" * 64


def hexint(s):
    return int("".join(s.split()), 16)


def rsn_ie(enterprise=False):
    """A minimal RSN element: CCMP with a PSK or 802.1X AKM."""
    akm = b"\x00\x0f\xac" + bytes((1 if enterprise else 2,))
    body = (b"\x01\x00" + b"\x00\x0f\xac\x04" + b"\x01\x00" + b"\x00\x0f\xac\x04"
            + b"\x01\x00" + akm + b"\x00\x00")
    return bytes((48, len(body))) + body


def beacon_pcapng(ssid=b"TestLab", channel=6, bssid=bytes.fromhex("001122334455"), rsn=None):
    """One beacon in a pcapng file, with no radio metadata."""
    header = bytearray(24)
    header[0] = 0x80
    header[4:10] = b"\xff" * 6
    header[10:16] = bssid
    header[16:22] = bssid
    fixed = b"\x00" * 8 + struct.pack("<HH", 100, 0x0411 if rsn else 0x0401)
    tags = bytes((0, len(ssid))) + ssid + bytes((3, 1, channel)) + (rsn or b"")
    pkt = bytes(header) + fixed + tags
    pad = (-len(pkt)) % 4
    epb_len = 32 + len(pkt) + pad
    shb = struct.pack("<IIIHHqI", 0x0a0d0d0a, 28, 0x1a2b3c4d, 1, 0, -1, 28)
    idb = struct.pack("<IIHHII", 1, 20, 105, 0, 65535, 20)
    epb = struct.pack("<IIIIIII", 6, epb_len, 0, 0, 0, len(pkt), len(pkt)) + pkt + b"\0" * pad + struct.pack("<I", epb_len)
    return shb + idb + epb


class FakeBettercap:
    def __init__(self, running=True, channels=(1, 6, 11), fail=None, reason="command", aps=None,
                 portal=False):
        self.running, self.channels = running, list(channels)
        self.fail, self.reason = fail, reason
        self.commands = []
        self.unreachable = False
        # When portal is true the DNS spoofer and HTTP server modules exist, as
        # on a bettercap that can run an evil twin; dns_on/http_on track them.
        self.portal = portal
        self.dns_on = self.http_on = self.net_on = False
        self.aps = list(aps) if aps is not None else [
            {"mac": "00:11:22:33:44:55", "hostname": "TestLab", "channel": 6, "rssi": -55,
             "encryption": "WPA2", "clients": [{"mac": "02:00:00:00:00:01"}], "handshake": True},
            {"mac": "66:77:88:99:aa:bb", "hostname": "Guest", "frequency": 2462, "rssi": -70,
             "encryption": "OPEN", "clients": [], "handshake": False},
        ]

    def modules(self, timeout=2):
        if self.unreachable:
            raise g.BettercapError("down")
        mods = [{"name": "wifi", "running": self.running, "state": {"channels": list(self.channels)}}]
        if self.portal:
            mods.append({"name": "dns.spoof", "running": self.dns_on, "state": {}})
            mods.append({"name": "http.server", "running": self.http_on, "state": {}})
            mods.append({"name": "net.recon", "running": self.net_on, "state": {}})
        return mods

    def wifi(self, timeout=2):
        if self.unreachable:
            raise g.BettercapError("down")
        return {"aps": list(self.aps)}

    def run(self, command, timeout=4):
        self.commands.append(command)
        if self.fail is not None and (self.fail is True or (callable(self.fail) and self.fail(command))):
            raise g.BettercapError(self.reason)
        if command == "wifi.recon on":
            self.running = True
        elif command == "wifi.recon off":
            self.running = False
        elif command.startswith("wifi.recon.channel "):
            value = command.split(" ", 1)[1]
            self.channels = [] if value == "clear" else [int(x) for x in value.split(",")]
        elif command == "dns.spoof on":
            self.dns_on = True
        elif command == "dns.spoof off":
            self.dns_on = False
        elif command == "http.server on":
            self.http_on = True
        elif command == "http.server off":
            self.http_on = False
        elif command == "net.recon on":
            self.net_on = True
        elif command == "net.recon off":
            self.net_on = False
        return {"success": True}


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

    def list_plugins(self):
        return {"plugins": [{"name": "grid", "enabled": True, "running": True},
                            {"name": "gps_listener", "enabled": False, "running": False}]}

    def toggle_plugin(self, name, enabled):
        if not isinstance(name, str) or not g.PLUGIN_NAME.fullmatch(name) or not isinstance(enabled, bool):
            raise g.RogueError("bad_request")
        self.ran.append("plugin:%s=%s" % (name, enabled))
        return self.list_plugins()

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
        p.send(t="cmd", id=7, do="passive")
        self.assertTrue(p.until("reply")["ok"])
        p.send(t="plugins_list", id=8)
        plugins = p.until("reply")
        self.assertEqual([x["name"] for x in plugins["plugins"]], ["grid", "gps_listener"])
        p.send(t="plugin_toggle", id=9, name="gps_listener", enabled=True)
        self.assertTrue(p.until("reply")["ok"])
        for bad in ("../x", "a b", None, ""):
            p.send(t="plugin_toggle", id=40, name=bad, enabled=True)
            self.assertEqual(p.until("reply")["code"], "bad_request")
        p.send(t="capture_delete", id=6, item=item)
        self.assertTrue(p.until("reply")["ok"])
        self.assertEqual(self.dev.ran, ["reboot", "passive", "plugin:gps_listener=True"])

    def test_rogue_protocol(self):
        p = self.connect()
        name = "TestLab_001122334455.pcapng"
        with open(os.path.join(self.dev.captures.folder, name), "wb") as fp:
            fp.write(beacon_pcapng())
        bettercap = FakeBettercap()
        now = [0.0]
        self.dev.rogue = g.RogueController(self.dev.captures, bettercap, clock=lambda: now[0])
        item = g.Captures.ident(name)
        p.send(t="rogue_status", id=10)
        self.assertEqual(p.until("reply"), {"t": "reply", "id": 10, "ok": True, "active": False,
                                            "item": None, "available": True, "encrypted": False,
                                            "portal": False, "portal_available": False,
                                            "channels": [1, 6, 11], "target": None})
        p.send(t="rogue_start", id=11, item=item, confirm=False)
        self.assertEqual(p.until("reply")["code"], "bad_request")
        p.send(t="rogue_start", id=12, item=item, confirm=True)
        started = p.until("reply")
        self.assertEqual((started["ok"], started["active"], started["item"], started["encrypted"]), (True, True, item, False))
        self.assertEqual(started["target"], {"visible": True, "rssi": -55, "channel": 6, "clients": 1, "handshake": True})
        self.assertEqual(bettercap.commands[-6:], [
            "wifi.recon.channel 6", 'set wifi.ap.ssid "TestLab"', "set wifi.ap.bssid 00:11:22:33:44:55",
            "set wifi.ap.channel 6", "set wifi.ap.encryption false", "wifi.ap",
        ])
        p.send(t="rogue_attack", id=13, item=item, action="deauth", confirm=True)
        self.assertEqual(p.until("reply")["code"], "busy")
        p.send(t="rogue_stop", id=14)
        stopped = p.until("reply")
        self.assertEqual((stopped["ok"], stopped["active"], stopped["item"]), (True, False, None))
        now[0] = 1.0
        p.send(t="rogue_attack", id=15, item=item, action="deauth", confirm=True)
        self.assertTrue(p.until("reply")["ok"])
        self.assertEqual(bettercap.commands[-3:], [
            "set wifi.deauth.open true", "set wifi.deauth.acquired true", "wifi.deauth 00:11:22:33:44:55",
        ])
        for bad in ("reboot", "wifi.deauth ff:ff:ff:ff:ff:ff", None, ["deauth"]):
            p.send(t="rogue_attack", id=16, item=item, action=bad, confirm=True)
            self.assertEqual(p.until("reply")["code"], "bad_request")
        p.send(t="rogue_start", id=17, item="../../etc/passwd", confirm=True)
        self.assertEqual(p.until("reply")["code"], "bad_request")
        now[0] = 2.0
        p.send(t="rogue_start", id=18, item=item, confirm=True)
        self.assertTrue(p.until("reply")["ok"])
        p.send(t="rogue_stop", id=19)
        self.assertTrue(p.until("reply")["ok"])
        now[0] = 3.0
        p.send(t="wifi_scan", id=20)
        scan = p.until("reply")
        self.assertEqual((scan["ok"], scan["available"], scan["running"], scan["channels"]), (True, True, True, [1, 6, 11]))
        self.assertEqual([a["name"] for a in scan["aps"]], ["TestLab", "Guest"])
        self.assertEqual({k: scan["aps"][0][k] for k in ("channel", "rssi", "clients", "secure", "handshake")},
                         {"channel": 6, "rssi": -55, "clients": 1, "secure": True, "handshake": True})
        self.assertEqual(scan["aps"][1]["secure"], False)
        self.assertEqual(len(scan["aps"][0]["id"]), 16)
        self.assertNotIn("11:22:33", scan["aps"][0]["id"])
        p.send(t="wifi_channel", id=21, channel=6)
        locked = p.until("reply")
        self.assertEqual((locked["ok"], locked["channels"]), (True, [6]))
        self.assertEqual(bettercap.commands[-1], "wifi.recon.channel 6")
        now[0] = 3.5
        p.send(t="wifi_channel", id=22, channel=0)
        self.assertEqual(p.until("reply")["channels"], [])
        self.assertEqual(bettercap.commands[-1], "wifi.recon.channel clear")
        for bad in (254, -1, True, "6", None):
            p.send(t="wifi_channel", id=23, channel=bad)
            self.assertEqual(p.until("reply")["code"], "bad_request")
        p.send(t="rogue_status", id=24, item=item)
        self.assertEqual(p.until("reply")["target"]["visible"], True)
        p.send(t="rogue_status", id=25, item="../../etc/passwd")
        self.assertEqual(p.until("reply")["code"], "bad_request")
        p.send(t="rogue_start", id=26, item=item, encrypted="yes", confirm=True)
        self.assertEqual(p.until("reply")["code"], "bad_request")
        now[0] = 4.0
        p.send(t="rogue_start", id=27, item=item, encrypted=True, confirm=True)
        self.assertEqual(p.until("reply")["encrypted"], True)
        self.assertEqual(bettercap.commands[-3:], ["set wifi.ap.channel 6", "set wifi.ap.encryption true", "wifi.ap"])
        self.link.close()
        self.wait(lambda: "wifi.recon off" in bettercap.commands)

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


class Rogue(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.folder = os.path.join(self.dir, "handshakes")
        os.mkdir(self.folder)
        self.captures = g.Captures(self.folder)
        self.name = "TestLab_001122334455.pcapng"
        self.item = g.Captures.ident(self.name)

    def capture(self, name=None, data=None):
        with open(os.path.join(self.folder, name or self.name), "wb") as fp:
            fp.write(beacon_pcapng() if data is None else data)

    def test_quoting_and_capture_metadata(self):
        self.assertEqual(g.rogue_value("TestLab"), '"TestLab"')
        self.assertEqual(g.rogue_value('a "b'), '\'a "b\'')
        self.assertEqual(g.rogue_value("a'b"), '"a\'b"')
        for bad in ('', 'a"b\'c', ' x', 'x ', 'x\ny', 'x' * 33, '<empty>', None, 3, '""', "''"):
            self.assertIsNone(g.rogue_value(bad), bad)
        data = beacon_pcapng(ssid=b"TestLab", channel=11)
        self.assertEqual(g.rogue_ap_info(self.name, data),
                         {"ssid": "TestLab", "bssid": "00:11:22:33:44:55", "channel": 11})
        self.assertIsNone(g.rogue_ap_info("x_001122334455.pcapng", os.urandom(4096)))
        for bad in ("000000000000", "ffffffffffff", "011122334455", "nothex"):
            self.assertFalse(g.valid_bssid_hex(bad))
        self.assertTrue(g.valid_bssid_hex("001122334455"))

    def test_beacon_commands_and_restore(self):
        self.capture()
        bc = FakeBettercap(channels=(1, 6, 11))
        rogue = g.RogueController(self.captures, bc)
        idle = {"active": False, "item": None, "available": True, "encrypted": False,
                "portal": False, "portal_available": False, "channels": [1, 6, 11], "target": None}
        self.assertEqual(rogue.status(), idle)
        with self.assertRaises(g.RogueError) as e:
            rogue.start(self.item, False)
        self.assertEqual(e.exception.code, "bad_request")
        started = rogue.start(self.item, True)
        target = {"visible": True, "rssi": -55, "channel": 6, "clients": 1, "handshake": True}
        self.assertEqual(started, {"active": True, "item": self.item, "available": True, "encrypted": False,
                                   "portal": False, "portal_available": False,
                                   "channels": [6], "target": target})
        self.assertEqual(bc.commands, [
            "wifi.recon.channel 6", 'set wifi.ap.ssid "TestLab"', "set wifi.ap.bssid 00:11:22:33:44:55",
            "set wifi.ap.channel 6", "set wifi.ap.encryption false", "wifi.ap",
        ])
        self.assertEqual(rogue.status(), {"active": True, "item": self.item, "available": True, "encrypted": False,
                                          "portal": False, "portal_available": False,
                                          "channels": [6], "target": target})
        with self.assertRaises(g.RogueError) as e:
            rogue.start(self.item, True)
        self.assertEqual(e.exception.code, "busy")
        stopped = rogue.stop()
        self.assertEqual(stopped, idle)
        self.assertEqual(bc.commands[-3:], ["wifi.recon.channel 1,6,11", "wifi.recon off", "wifi.recon on"])
        self.assertEqual(rogue.status(), idle)

    def test_starts_and_stops_wifi_when_it_was_off(self):
        self.capture()
        bc = FakeBettercap(running=False)
        rogue = g.RogueController(self.captures, bc)
        rogue.start(self.item, True)
        self.assertEqual(bc.commands[0], "wifi.recon on")
        rogue.stop()
        self.assertEqual(bc.commands[-2:], ["wifi.recon.channel 1,6,11", "wifi.recon off"])
        self.assertFalse(bc.running)

    def test_errors_rollback_and_availability(self):
        self.capture()
        self.capture("other_001122334455.pcapng", os.urandom(3000))
        other = g.Captures.ident("other_001122334455.pcapng")
        bc = FakeBettercap(fail=lambda command: command == "wifi.ap")
        now = [0.0]
        rogue = g.RogueController(self.captures, bc, clock=lambda: now[0])
        with self.assertRaises(g.RogueError) as e:
            rogue.start(other, True)
        self.assertEqual(e.exception.code, "no_ap")
        with self.assertRaises(g.RogueError) as e:
            rogue.start("0000000000000000", True)
        self.assertEqual(e.exception.code, "not_found")
        now[0] = 1.0
        with self.assertRaises(g.RogueError) as e:
            rogue.start(self.item, True)
        self.assertEqual(e.exception.code, "failed")
        self.assertIn("wifi.recon off", bc.commands)
        self.assertEqual(rogue.status()["active"], False)
        now[0] = 2.0
        bc.unreachable = True
        self.assertEqual(rogue.status()["available"], False)
        no_bc = g.RogueController(self.captures, None)
        with self.assertRaises(g.RogueError) as e:
            no_bc.start(self.item, True)
        self.assertEqual(e.exception.code, "unavailable")

    def test_attack_and_release(self):
        self.capture()
        bc = FakeBettercap()
        now = [0.0]
        rogue = g.RogueController(self.captures, bc, clock=lambda: now[0])
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(self.item, "reboot", True)
        self.assertEqual(e.exception.code, "bad_request")
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(self.item, "deauth", False)
        self.assertEqual(e.exception.code, "bad_request")
        self.assertEqual(rogue.attack(self.item, "deauth", True)["active"], False)
        self.assertEqual(bc.commands[-1], "wifi.deauth 00:11:22:33:44:55")
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(self.item, "assoc", True)
        self.assertEqual(e.exception.code, "busy")
        now[0] = 1.0
        rogue.attack(self.item, "assoc", True)
        self.assertEqual(bc.commands[-1], "wifi.assoc 00:11:22:33:44:55")
        now[0] = 2.0
        bc.running = False
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(self.item, "deauth", True)
        self.assertEqual(e.exception.code, "unavailable")
        bc.running = True
        now[0] = 3.0
        rogue.start(self.item, True)
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(self.item, "deauth", True)
        self.assertEqual(e.exception.code, "busy")
        rogue.released()
        self.assertIn("wifi.recon off", bc.commands)

    def test_bettercap_http_contract(self):
        seen = []
        auth = "Basic " + base64.b64encode(b"pwnagotchi:secret").decode()

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def reply(self, status, body, kind="application/json"):
                self.send_response(status)
                self.send_header("Content-Type", kind)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                if self.headers.get("Authorization") != auth:
                    return self.reply(401, b"no")
                seen.append(("GET", self.path, None))
                if self.path == "/api/session/wifi":
                    return self.reply(200, b'{"aps":[]}')
                self.reply(200, json.dumps([{"name": "wifi", "running": True,
                                             "state": {"channels": [1, 6]}}]).encode())

            def do_POST(self):
                if self.headers.get("Authorization") != auth:
                    return self.reply(401, b"no")
                size = int(self.headers.get("Content-Length") or 0)
                payload = self.rfile.read(size)
                seen.append(("POST", self.path, payload))
                if json.loads(payload).get("cmd") == "bad":
                    return self.reply(400, b"unknown command", "text/plain")
                self.reply(200, b'{"success":true}')

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        bc = g.Bettercap(host="127.0.0.1", port=server.server_address[1], username="pwnagotchi", password="secret")
        self.assertEqual(bc.modules()[0]["name"], "wifi")
        self.assertEqual(bc.wifi(), {"aps": []})
        self.assertTrue(bc.run("wifi.ap")["success"])
        self.assertEqual(seen, [("GET", "/api/session/modules", None), ("GET", "/api/session/wifi", None),
                                ("POST", "/api/session", b'{"cmd":"wifi.ap"}')])
        with self.assertRaises(g.BettercapError) as e:
            bc.run("bad")
        self.assertEqual(e.exception.reason, "command")
        wrong = g.Bettercap(host="127.0.0.1", port=server.server_address[1], username="x", password="y")
        with self.assertRaises(g.BettercapError) as e:
            wrong.modules()
        self.assertEqual(e.exception.reason, "status")

    def test_scan_channel_and_target(self):
        self.capture()
        bc = FakeBettercap()
        now = [0.0]
        rogue = g.RogueController(self.captures, bc, clock=lambda: now[0])
        scan = rogue.scan()
        self.assertEqual((scan["available"], scan["running"], scan["channels"]), (True, True, [1, 6, 11]))
        self.assertEqual([(a["name"], a["channel"], a["rssi"], a["clients"], a["secure"], a["handshake"])
                          for a in scan["aps"]],
                         [("TestLab", 6, -55, 1, True, True), ("Guest", 11, -70, 0, False, False)])
        ids = [a["id"] for a in scan["aps"]]
        self.assertEqual(len(set(ids)), 2)
        self.assertTrue(all(g.RogueController.ID.fullmatch(i) for i in ids))
        self.assertEqual(rogue.channel(6)["channels"], [6])
        self.assertEqual(bc.commands, ["wifi.recon.channel 6"])
        now[0] = 0.5
        self.assertEqual(rogue.channel(0)["channels"], [])
        self.assertEqual(bc.commands[-1], "wifi.recon.channel clear")
        for bad in (-1, 254, True, "6", None, 1.5):
            with self.assertRaises(g.RogueError) as e:
                rogue.channel(bad)
            self.assertEqual(e.exception.code, "bad_request")
        now[0] = 1.0
        self.assertEqual(rogue.status(self.item)["target"],
                         {"visible": True, "rssi": -55, "channel": 6, "clients": 1, "handshake": True})
        now[0] = 2.0
        bc.aps = []
        self.assertEqual(rogue.status(self.item)["target"],
                         {"visible": False, "rssi": None, "channel": None, "clients": 0, "handshake": False})
        with self.assertRaises(g.RogueError) as e:
            rogue.status("../../etc/passwd")
        self.assertEqual(e.exception.code, "bad_request")
        now[0] = 3.0
        rogue.start(self.item, True, encrypted=True)
        with self.assertRaises(g.RogueError) as e:
            rogue.channel(1)
        self.assertEqual(e.exception.code, "busy")
        self.assertEqual(rogue.status()["encrypted"], True)
        bc.unreachable = True
        now[0] = 4.0
        self.assertEqual(rogue.status()["available"], False)
        self.assertEqual(rogue.scan(), {"available": False, "running": False, "channels": [], "aps": []})
        no_bc = g.RogueController(self.captures, None)
        with self.assertRaises(g.RogueError) as e:
            no_bc.channel(6)
        self.assertEqual(e.exception.code, "unavailable")
        self.assertEqual(no_bc.scan(), {"available": False, "running": False, "channels": [], "aps": []})

    def test_evil_twin_portal(self):
        self.capture()
        # Without the DNS spoofer and HTTP server, the portal is refused.
        bare = FakeBettercap()
        rogue = g.RogueController(self.captures, bare, clock=lambda: [0.0][0])
        self.assertEqual(rogue.status()["portal_available"], False)
        with self.assertRaises(g.RogueError) as e:
            rogue.start(self.item, True, portal=True)
        self.assertEqual(e.exception.code, "no_portal")
        # With both modules present the evil twin brings them up in order.
        bc = FakeBettercap(portal=True)
        now = [0.0]
        rogue = g.RogueController(self.captures, bc, clock=lambda: now[0])
        self.assertEqual(rogue.status()["portal_available"], True)
        started = rogue.start(self.item, True, portal=True)
        self.assertEqual((started["portal"], started["portal_available"]), (True, True))
        self.assertEqual(bc.commands[-7:], [
            "set http.server.path %s" % g.PORTAL_DIR,
            "set http.server.address %s" % g.PORTAL_ADDR,
            "http.server on",
            "set dns.spoof.all true",
            "set dns.spoof.address %s" % g.PORTAL_ADDR,
            "net.recon on",
            "dns.spoof on",
        ])
        self.assertTrue(bc.dns_on and bc.http_on and bc.net_on)
        stopped = rogue.stop()
        self.assertEqual(stopped["portal"], False)
        # The portal is torn down first, then wifi.recon is put back as it was.
        down = bc.commands.index("dns.spoof off")
        self.assertEqual(bc.commands[down:down + 3], ["dns.spoof off", "net.recon off", "http.server off"])
        self.assertFalse(bc.dns_on or bc.http_on or bc.net_on)
        self.assertEqual(bc.commands[-3:], ["wifi.recon.channel 1,6,11", "wifi.recon off", "wifi.recon on"])

    def test_portal_page(self):
        folder = os.path.join(self.dir, "portal")
        g.write_portal(folder)
        with open(os.path.join(folder, "index.html"), encoding="utf-8") as fp:
            text = fp.read()
        self.assertIn("<form", text)
        self.assertIn("password", text)

    def test_passive_file(self):
        folder = os.path.join(self.dir, "confd")
        g.write_passive(folder)
        path = os.path.join(folder, "gotchidock-passive.toml")
        with open(path) as fp:
            text = fp.read()
        for key in ("deauth = false", "associate = false", "advertise = false"):
            self.assertIn(key, text)
        self.assertEqual(os.stat(path).st_mode & 0o777, 0o600)

    def test_attack_target_errors(self):
        self.capture("no_suffix.pcapng", os.urandom(2000))
        no_suffix = g.Captures.ident("no_suffix.pcapng")
        bc = FakeBettercap(fail=lambda command: command.startswith("wifi.deauth"), reason="command")
        now = [0.0]
        rogue = g.RogueController(self.captures, bc, clock=lambda: now[0])
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(no_suffix, "deauth", True)
        self.assertEqual(e.exception.code, "no_target")
        self.capture()
        now[0] = 1.0
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(self.item, "deauth", True)
        self.assertEqual(e.exception.code, "no_target")
        bc.fail, bc.reason = True, "status"
        now[0] = 2.0
        with self.assertRaises(g.RogueError) as e:
            rogue.attack(self.item, "deauth", True)
        self.assertEqual(e.exception.code, "failed")


class FakeProc:
    def __init__(self):
        self.alive = True

    def poll(self):
        return None if self.alive else 0

    def terminate(self):
        self.alive = False

    def kill(self):
        self.alive = False

    def wait(self, timeout=None):
        self.alive = False
        return 0


class FakeSystem:
    """Stands in for the privileged host: records argv, never touches the radio."""

    def __init__(self, tools=("hostapd", "dnsmasq", "iw", "iptables", "ip"),
                 station="", leases="", dns=""):
        self.tools = set(tools)
        self.station, self.leases, self.dns = station, leases, dns
        self.commands = []
        self.procs = []

    def which(self, name):
        return ("/sbin/" + name) if name in self.tools else None

    class _R:
        stdout = b""

    def run(self, argv, timeout=8):
        self.commands.append(list(argv))
        return self._R()

    def try_run(self, argv, timeout=8):
        self.commands.append(list(argv))
        return True

    def output(self, argv, timeout=6):
        self.commands.append(list(argv))
        return self.station if "station" in argv else ""

    def spawn(self, argv):
        self.commands.append(list(argv))
        proc = FakeProc()
        self.procs.append((list(argv), proc))
        return proc

    def tail_text(self, path, limit=256 * 1024):
        if path.endswith("leases"):
            return self.leases
        if path.endswith("dns.log"):
            return self.dns
        return ""


class FakePortal:
    def __init__(self):
        self.captured = []
        self.started = self.stopped = 0

    def start(self, *a, **k):
        self.started += 1

    def stop(self):
        self.stopped += 1

    def record(self, ip, user, password):
        self.captured.append({"ip": ip, "user": user, "pass": password})

    def snapshot(self):
        return list(self.captured)


class EvilTwinTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.folder = os.path.join(self.dir, "handshakes")
        os.mkdir(self.folder)
        self.captures = g.Captures(self.folder)
        self.name = "TestLab_001122334455.pcapng"
        self.item = g.Captures.ident(self.name)
        with open(os.path.join(self.folder, self.name), "wb") as fp:
            fp.write(beacon_pcapng())

    def make(self, **kw):
        self.sys = FakeSystem(**kw)
        self.portal = FakePortal()
        twin = g.EvilTwin("wlan0mon", system=self.sys, portal=self.portal,
                          twin_dir=os.path.join(self.dir, "twin"), settle=0)
        self.now = [0.0]
        rogue = g.RogueController(self.captures, FakeBettercap(), clock=lambda: self.now[0], twin=twin)
        return twin, rogue

    def flat(self):
        return [" ".join(c) for c in self.sys.commands]

    def test_real_twin_brings_up_ap_dnsmasq_portal(self):
        twin, rogue = self.make()
        self.assertTrue(rogue.status()["portal_available"])
        started = rogue.start(self.item, True, portal=True)
        self.assertEqual((started["active"], started["portal"], started.get("twin")), (True, True, True))
        self.assertFalse(started["encrypted"])
        flat = self.flat()
        self.assertIn("iw dev wlan0mon interface add gd-ap0 type __ap", flat)
        self.assertIn("ip link set wlan0mon down", flat)  # give the radio to the AP
        self.assertIn("ip link set gd-ap0 address 00:11:22:33:44:55", flat)
        self.assertIn("ip addr add 10.0.0.1/24 dev gd-ap0", flat)
        self.assertTrue(any(c[0] == "hostapd" for c in self.sys.commands))
        self.assertTrue(any(c[0] == "dnsmasq" for c in self.sys.commands))
        self.assertEqual(self.portal.started, 1)
        # The config the AP is given clones the capture's SSID, BSSID and channel.
        with open(twin.HOSTAPD_CONF) as fp:
            conf = fp.read()
        self.assertIn("ssid2=%s" % b"TestLab".hex(), conf)
        self.assertIn("bssid=00:11:22:33:44:55", conf)
        self.assertIn("channel=6", conf)
        with open(twin.DNSMASQ_CONF) as fp:
            dns = fp.read()
        self.assertIn("dhcp-range=10.0.0.10,10.0.0.200", dns)
        self.assertIn("address=/#/10.0.0.1", dns)

    def test_diagnostics_report_clients_leases_queries_and_passwords(self):
        station = "Station aa:bb:cc:dd:ee:ff (on gd-ap0)\n\tsignal:  -42 dBm\n"
        leases = "1700000000 aa:bb:cc:dd:ee:ff 10.0.0.23 Johns-iPhone 01:aa\n"
        dns = "Jan  1 query[A] captive.apple.com from 10.0.0.23\nJan  1 query[A] example.com from 10.0.0.23\n"
        twin, rogue = self.make(station=station, leases=leases, dns=dns)
        rogue.start(self.item, True, portal=True)
        self.portal.record("10.0.0.23", "lemon@lab", "hunter2")
        self.now[0] = 2.0  # past the status cache window
        status = rogue.status()
        self.assertEqual(len(status["clients"]), 1)
        self.assertEqual(status["clients"][0]["rssi"], -42)
        self.assertEqual(len(status["clients"][0]["id"]), 16)
        self.assertNotIn("bb:cc", status["clients"][0]["id"])
        self.assertEqual(status["leases"][0]["ip"], "10.0.0.23")
        self.assertEqual(status["leases"][0]["name"], "Johns-iPhone")
        self.assertEqual(status["queries"][0], "example.com")
        self.assertIn("captive.apple.com", status["queries"])
        self.assertEqual(status["captured"][0]["pass"], "hunter2")

    def test_stop_tears_everything_down(self):
        twin, rogue = self.make()
        rogue.start(self.item, True, portal=True)
        proc_count = len(self.sys.procs)
        stopped = rogue.stop()
        self.assertEqual((stopped["active"], stopped["portal"]), (False, False))
        self.assertFalse(twin.up)
        self.assertEqual(self.portal.stopped, 1)
        self.assertTrue(all(not p.alive for _, p in self.sys.procs))
        self.assertEqual(proc_count, 2)
        flat = self.flat()
        self.assertIn("iw dev gd-ap0 del", flat)
        self.assertIn("ip link set wlan0mon up", flat)  # radio handed back to recon
        self.assertTrue(any(c[:4] == ["iptables", "-t", "nat", "-D"] for c in self.sys.commands))

    def test_refused_when_tools_missing(self):
        twin, rogue = self.make(tools=("iw", "ip"))
        self.assertFalse(rogue.status()["portal_available"])
        with self.assertRaises(g.RogueError) as e:
            rogue.start(self.item, True, portal=True)
        self.assertEqual(e.exception.code, "no_portal")

    def test_portal_records_only_real_submissions(self):
        portal = g.Portal()
        portal.record("10.0.0.5", "", "")
        self.assertEqual(portal.snapshot(), [])
        portal.record("10.0.0.5", "me", "secret")
        shot = portal.snapshot()
        self.assertEqual((shot[0]["user"], shot[0]["pass"]), ("me", "secret"))
        self.assertIsInstance(shot[0]["time"], int)


class Kinds(unittest.TestCase):
    def test_capture_kind_from_beacon(self):
        name = "x_001122334455.pcapng"
        self.assertEqual(g.capture_kind(name, beacon_pcapng(ssid=b"FreeWifi")), "open")
        self.assertEqual(g.capture_kind(name, beacon_pcapng(ssid=b"Home", rsn=rsn_ie())), "secure")
        self.assertEqual(g.capture_kind(name, beacon_pcapng(ssid=b"eduroam", rsn=rsn_ie(enterprise=True))), "enterprise")
        self.assertEqual(g.capture_kind(name, beacon_pcapng(ssid=b"iPhone de Lemon")), "hotspot")
        self.assertEqual(g.capture_kind(name, beacon_pcapng(ssid=b"")), "hidden")
        self.assertIsNone(g.capture_kind(name, os.urandom(2048)))
        for kind in ("hotspot", "open", "secure", "enterprise", "hidden"):
            self.assertIn(kind, g.CAPTURE_KINDS)

    def test_capture_kind_falls_back_to_the_name(self):
        # Handshake files often carry no beacon; the name and an EAPOL frame still tell a lot.
        eapol = b"\xaa\xaa\x03\x00\x00\x00\x88\x8e" + b"\x01\x03\x00\x5f"
        self.assertEqual(g.capture_kind("Home_001122334455.pcap", eapol), "secure")
        self.assertEqual(g.capture_kind("iPhone de Lemon_001122334455.pcap", eapol), "hotspot")
        self.assertEqual(g.capture_kind("_001122334455.pcap", eapol), "hidden")
        self.assertIsNone(g.capture_kind("Plain_001122334455.pcap", b"no handshake here"))
        # A real beacon still wins over the name.
        self.assertEqual(g.capture_kind("iPhone_001122334455.pcap", beacon_pcapng(ssid=b"FreeWifi")), "open")

    def test_describe_caches_the_kind(self):
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder)
        name = "Home_001122334455.pcapng"
        with open(os.path.join(folder, name), "wb") as fp:
            fp.write(beacon_pcapng(ssid=b"Home", rsn=rsn_ie()))
        caps = g.Captures(folder)
        page = caps.page(0)
        self.assertEqual(page["items"][0]["kind"], "secure")
        self.assertEqual(caps.kinds[name], "secure")
        # A settled classification is not read again.
        caps.open = lambda *_: (_ for _ in ()).throw(AssertionError("re-read"))
        self.assertEqual(caps.kind(name), "secure")

    def test_plugin_conf(self):
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder)
        g.write_plugin_conf(folder, "gps_listener", True)
        path = os.path.join(folder, "gotchidock-plugin-gps_listener.toml")
        with open(path) as fp:
            self.assertIn("main.plugins.gps_listener.enabled = true", fp.read())
        self.assertEqual(os.stat(path).st_mode & 0o777, 0o600)
        g.write_plugin_conf(folder, "gps_listener", False)
        with open(path) as fp:
            self.assertIn("= false", fp.read())
        for bad in ("../x", "a b", "", None):
            with self.assertRaises(g.RogueError):
                g.write_plugin_conf(folder, bad, True)

    def test_convert_runs_hcxpcapngtool(self):
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder)
        name = "Home_001122334455.pcapng"
        with open(os.path.join(folder, name), "wb") as fp:
            fp.write(beacon_pcapng(ssid=b"Home", rsn=rsn_ie()))
        caps = g.Captures(folder)
        ident = g.Captures.ident(name)
        orig = g.hcx_tool
        self.addCleanup(setattr, g, "hcx_tool", orig)
        # With no tool the request is refused, so the app can hide the action.
        g.hcx_tool = lambda: None
        with self.assertRaises(g.RogueError) as cm:
            caps.convert(ident)
        self.assertEqual(cm.exception.code, "unavailable")
        # A stand-in tool writes 22000 lines to the -o file; the real one is not in the test image.
        tool = os.path.join(folder, "faketool.sh")
        with open(tool, "w") as fp:
            fp.write('#!/bin/sh\nprintf "WPA*02*aaa*1\\nWPA*02*bbb*2\\n\\n" > "$2"\n')
        os.chmod(tool, 0o755)
        g.hcx_tool = lambda: tool
        result = caps.convert(ident)
        self.assertEqual(result["count"], 2)
        self.assertEqual(result["truncated"], False)
        self.assertIn("WPA*02*aaa*1", result["hashes"])
        self.assertEqual(result["hashes"].count("\n"), 1)
        # An empty output means no handshake was found.
        with open(tool, "w") as fp:
            fp.write('#!/bin/sh\n: > "$2"\n')
        with self.assertRaises(g.RogueError) as cm:
            caps.convert(ident)
        self.assertEqual(cm.exception.code, "no_hash")
        with self.assertRaises(KeyError):
            caps.convert("deadbeefdeadbeef")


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
