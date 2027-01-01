package io.github.gotchidock

import io.github.gotchidock.link.BootPhase
import io.github.gotchidock.link.BootProgress
import io.github.gotchidock.link.Fix
import android.net.NetworkCapabilities
import io.github.gotchidock.link.LocalLinks
import io.github.gotchidock.link.LogBatch
import io.github.gotchidock.link.NmeaServer
import io.github.gotchidock.link.PlainWeb
import io.github.gotchidock.link.PwnDroidServer
import io.github.gotchidock.link.RogueState
import io.github.gotchidock.link.Role
import io.github.gotchidock.link.Transport
import io.github.gotchidock.link.Wire
import io.github.gotchidock.ui.fileName
import io.github.gotchidock.ui.mercator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.file.Files
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LogicTest {
    @Test fun `rogue state ignores malformed fields`() {
        fun state(json: String) = RogueState.of(Wire.decode(json.toByteArray()))
        assertEquals(RogueState(true, "0000000000000001", true), state("""{"t":"r","active":true,"item":"0000000000000001","available":true}"""))
        assertEquals(RogueState(false, null, true), state("""{"t":"r","active":false,"item":"0000000000000001","available":true}"""))
        assertEquals(RogueState(true, null, false), state("""{"t":"r","active":true,"item":"../../etc/passwd","available":"true"}"""))
        assertEquals(RogueState(true, null, false), state("""{"t":"r","active":true,"item":"000000000000000A"}"""))
        val full = state("""{"t":"r","active":true,"item":"0000000000000001","available":true,"encrypted":true,"portal":true,"portal_available":true,"channels":[1,6,999,"x"],"target":{"visible":true,"rssi":-48,"channel":6,"clients":2,"handshake":true},"twin":true,"clients":[{"id":"00112233aabbccdd","rssi":-40}],"leases":[{"id":"00112233aabbccdd","ip":"10.0.0.5","name":"x"}],"queries":["a.com","a.com","b.com"],"captured":[{"time":1,"user":"u","pass":"p"},{"user":"","pass":""}]}""")
        assertEquals(listOf(1, 6), full.channels)
        assertTrue(full.encrypted)
        assertTrue(full.portal)
        assertTrue(full.portalAvailable)
        assertEquals(io.github.gotchidock.link.RogueTarget(true, -48, 6, 2, true), full.target)
        // Real evil twin diagnostics: association, leases, DNS and captured credentials.
        assertTrue(full.twin)
        assertEquals(1, full.clients.size)
        assertEquals("10.0.0.5", full.leases[0].ip)
        assertEquals(listOf("a.com", "a.com", "b.com"), full.queries)
        assertEquals(1, full.captured.size)
        assertEquals("p", full.captured[0].password)
        // twin and portal are only believed while the AP is active.
        assertFalse(state("""{"t":"r","active":false,"portal":true,"portal_available":true}""").portal)
        assertFalse(state("""{"t":"r","active":false,"twin":true}""").twin)
    }

    @Test fun `wifi scan ignores malformed access points`() {
        val scan = io.github.gotchidock.link.WifiScan.of(
            Wire.decode("""{"t":"r","available":true,"running":true,"channels":[6,0],"aps":[{"id":"0000000000000001","name":"Lab","channel":6,"rssi":-50,"clients":2,"secure":true,"handshake":true,"stations":[{"id":"00000000000000aa","rssi":-60,"vendor":"Apple"},{"id":"../x"}]},{"id":"../x","name":"bad"},{"id":"0000000000000002","name":"Guest","channel":11,"rssi":-70}]}""".toByteArray()),
        )
        assertEquals(listOf(6), scan.channels)
        assertEquals(2, scan.aps.size)
        assertEquals(1, scan.aps[0].stations.size)
        assertEquals(io.github.gotchidock.link.Station("00000000000000aa", -60, "Apple"), scan.aps[0].stations[0])
        assertEquals(false, scan.aps[1].secure)
        assertEquals(false, scan.aps[1].handshake)
    }

    @Test fun `capture kind and plugin parsing`() {
        val capture = io.github.gotchidock.link.Capture.of(
            Wire.decode("""{"t":"r","id":"0000000000000001","name":"Home_001122334455","size":10,"time":1,"kind":"secure"}""".toByteArray()),
        )
        assertEquals(io.github.gotchidock.link.NetworkKind.SECURE, capture?.kind)
        assertNull(io.github.gotchidock.link.NetworkKind.of("bogus"))
        val plugin = io.github.gotchidock.link.Plugin.of(
            Wire.decode("""{"t":"r","name":"gps_listener","enabled":true,"running":false}""".toByteArray()),
        )
        assertEquals(io.github.gotchidock.link.Plugin("gps_listener", true, false), plugin)
        assertNull(io.github.gotchidock.link.Plugin.of(Wire.decode("""{"t":"r","name":"../etc"}""".toByteArray())))
    }

    @Test fun `listens on tethers, never on mobile data or unknown interfaces`() {
        assertEquals(Transport.USB, LocalLinks.classify("eth0", Role.SHARED_OR_UNKNOWN))
        assertEquals(Transport.USB, LocalLinks.classify("usb0", Role.SHARED_OR_UNKNOWN))
        assertEquals(Transport.BLUETOOTH, LocalLinks.classify("bt-pan", Role.SHARED_OR_UNKNOWN))
        assertEquals(Transport.NETWORK, LocalLinks.classify("wlan0", Role.WIFI))
        assertEquals(Transport.NETWORK, LocalLinks.classify("tun0", Role.VPN))
        for (name in listOf("rmnet_data0", "ccmni1", "v4-rmnet0", "dummy0", "p2p0", "tun1")) {
            assertNull(name, LocalLinks.classify(name, Role.SHARED_OR_UNKNOWN))
        }
        assertNull(LocalLinks.classify("rmnet0", Role.OTHER))
        assertNull("client on the cable", LocalLinks.classify("eth0", Role.ETHERNET))
        // Android 15 and later may list tethered interfaces as networks of their own.
        fun seen(name: String, local: Boolean, transport: Int) = LocalLinks.classify(name, LocalLinks.role(local) { it == transport })
        assertEquals(Transport.USB, seen("eth0", true, NetworkCapabilities.TRANSPORT_ETHERNET))
        assertEquals(Transport.BLUETOOTH, seen("bt-pan", true, NetworkCapabilities.TRANSPORT_BLUETOOTH))
        assertEquals(Transport.NETWORK, seen("wlan1", true, NetworkCapabilities.TRANSPORT_WIFI))
        assertNull(seen("eth0", false, NetworkCapabilities.TRANSPORT_ETHERNET))
        assertNull(seen("rmnet0", false, NetworkCapabilities.TRANSPORT_CELLULAR))
        assertNull(seen("rmnet0", true, NetworkCapabilities.TRANSPORT_CELLULAR))
    }

    @Test fun `diagnosis tells a power-only cable from tethering being off`() {
        fun of(f: Facts) = diagnose(f).associate { it.check to (it.result to it.fix) }
        val base = Facts(Transport.USB, running = true, paired = true, gpsAllowed = true, gpsOn = true)
        val none = of(base)
        assertEquals(Result.FAILED to Remedy.HELP_CABLE, none[Check.USB])
        assertEquals(Result.UNKNOWN, none[Check.SHARING]?.first)
        val seen = of(base.copy(usbPi = true))
        assertEquals(Result.OK, seen[Check.USB]?.first)
        assertEquals(Result.FAILED to Remedy.OPEN_SHARING, seen[Check.SHARING])
        assertEquals(Result.UNKNOWN, seen[Check.PI]?.first)
        val shared = of(base.copy(usbPi = true, links = setOf(Transport.USB), listening = true))
        assertEquals(Result.WAITING, shared[Check.PI]?.first)
        val all = of(base.copy(usbPi = true, links = setOf(Transport.USB), listening = true, connected = true, piGps = "ok"))
        assertTrue(all.values.all { it.first == Result.OK })
        assertEquals(Result.FAILED to Remedy.ALLOW_NETWORK, of(base.copy(localNetworkAllowed = false))[Check.PERMISSION])
    }

    @Test fun `recognises USB network gadgets`() {
        assertTrue(isNetworkGadget(0x2e8a, 0x0013, emptyList()))
        assertTrue(isNetworkGadget(0x1d6b, 0x0104, listOf(Triple(2, 6, 0))))
        assertTrue(isNetworkGadget(0x1d6b, 0x0104, listOf(Triple(0xe0, 1, 3))))
        assertFalse(isNetworkGadget(0x046d, 0xc31c, listOf(Triple(3, 1, 1))))
    }

    @Test fun `start tracking`() {
        val services = BootProgress(BootPhase.SERVICES, 10, 90, null, emptyList())
        var b = Boot(0, true, 120)
        assertEquals(BootStage.PI, b.stage)
        b = b.reach(BootStage.PI, 100_000).progress(services, 110_000)
        assertEquals(BootStage.SERVICES, b.stage)
        assertEquals(100L, b.duration(BootStage.PI))
        val failed = b.progress(services.copy(phase = BootPhase.FAILED, failed = listOf("x.service")), 120_000)
        assertEquals(BootEnd.FAILED, failed.end)
        assertEquals("a restarted service clears the failure", null, failed.progress(services, 121_000).end)
        assertEquals(BootEnd.READY, failed.reach(BootStage.READY, 130_000).end)
        assertFalse(b.isLate(239_000))
        assertTrue(b.isLate(241_000))
        assertEquals(BootEnd.TIMEOUT, b.tick(Boot.MAX_MS + 1).end)
        assertEquals(130L, Device("a", "a", starts = listOf(400, 120, 130)).typicalStart)
    }

    @Test fun `log lines are parsed, bounded and resumable`() {
        val line = LogBuffer.parse(0, "[2026-01-01 12:00:15,010] [ERROR] [Thread-6] boom")
        assertEquals(LogLine(0, "12:00:15", "[Thread-6] boom", Level.ERROR), line)
        assertEquals("plain text", LogBuffer.parse(0, "plain text").text)
        val buffer = LogBuffer(100)
        val all = buffer.add(LogBatch("x", List(500) { "l$it" }, "1:2", 7, true), { "lost $it" }, "gap")
        assertEquals(100, all.size)
        assertEquals("1:2", buffer.cursor)
        assertEquals(all.size, all.map { it.id }.toSet().size)
    }

    @Test fun `masking removes addresses and known name positions`() {
        val text = LogBuffer.mask(
            "!!! captured new handshake on channel 6, -61 dBm: 02:00:00:00:00:01 (Vendor) -> Example Net [02:00:00:00:00:02 (Vendor)] !!! from 192.0.2.7 48.00012",
        )
        for (secret in listOf("02:00", "192.0.2", "48.00012")) assertFalse(secret, secret in text)
        assertFalse("Example Net" in LogBuffer.mask("sending association frame to Example Net (02:00:00:00:00:02) on channel 6"))
    }

    @Test fun `NMEA sentences`() {
        val fix = Fix(48.1173, -11.516667, 545.4, 4f, 10f, "2026-03-23T12:35:19.000Z", 0)
        val (gga, rmc) = NmeaServer.sentences(fix).trim().split("\r\n")
        assertTrue(gga, gga.startsWith("\$GPGGA,123519.00,4807.0380,N,01131.0000,W,1,08,"))
        assertTrue(rmc, rmc.contains(",230326,,,A*"))
        for (s in listOf(gga, rmc)) {
            val (body, sum) = s.drop(1).split('*')
            assertEquals(sum.toInt(16), body.fold(0) { a, c -> a xor c.code })
        }
        assertTrue(NmeaServer.sentences(fix.copy(latitude = 47.99999999)).contains(",4800.0000,N,"))
    }

    @Test fun `PNG header is checked before decoding`() {
        val good = File(FakeGotchi.repo, "tools/fake-gotchi/faces/awake.png").readBytes()
        assertEquals(250 to 122, FaceDecoder.size(good))
        val bomb = good.copyOf().also { it[16] = 0x7f }
        assertNull(FaceDecoder.size(bomb))
        assertNull(FaceDecoder.size(ByteArray(100)))
        assertNull(FaceDecoder.size(good.copyOf(20)))
        assertNull(FaceDecoder.mask(intArrayOf(0xffff0000.toInt())))
        assertEquals(listOf(0xff shl 24, 0, 0), FaceDecoder.mask(intArrayOf(0xff shl 24, -1, -1))!!.toList())
        assertEquals("inverted screen", listOf(0, 0xff shl 24, 0), FaceDecoder.mask(intArrayOf(0xff shl 24, -1, 0xff shl 24))!!.toList())
    }

    @Test fun `still phone slows the GPS`() {
        val s = Stillness()
        assertFalse(s.update(48.0, 2.0, 5f, 0))
        assertFalse(s.update(48.00001, 2.0, 5f, 119_000))
        assertTrue(s.update(48.00001, 2.0, 5f, 121_000))
        assertFalse(s.update(48.001, 2.0, 5f, 122_000))
    }

    @Test fun `store round trip`() {
        val saved = Sample0.saved
        assertEquals(saved, Store.decode(Store.encode(saved)))
        assertEquals(Settings(), Store.decode(kotlinx.serialization.json.JsonObject(emptyMap())).settings)
    }

    @Test fun `file names from radio frames are reduced`() {
        val c = io.github.gotchidock.link.Capture("0000000000000001", "../..\u0000/etc", 0, 0)
        assertEquals("_..__etc.pcapng", c.fileName())
        assertFalse('/' in c.fileName() || c.fileName().startsWith("."))
    }

    @Test fun `mercator`() {
        assertEquals(0.5, mercator(0.0, 0.0).first, 1e-9)
        assertEquals(0.5, mercator(0.0, 0.0).second, 1e-9)
    }

    @Test fun `plain web interface, with password and CSRF`() {
        val port = ServerSocket(0).use { it.localPort }
        FakeGotchi(ServerSocket(0).use { it.localPort }, "--web", "$port", "--web-password", "secret").use { pi ->
            fun web(password: String?, allowed: Boolean = true) = PlainWeb("127.0.0.1", "user", password, port) { allowed }
            until("web server") {
                try {
                    web("secret").face().isNotEmpty()
                } catch (_: IOException) {
                    false
                }
            }
            assertNotNull(FaceDecoder.size(web("secret").face()))
            assertThrows(PlainWeb.Denied::class.java) { web("wrong").face() }
            assertThrows(IOException::class.java) { web("secret", allowed = false).face() }
            web("secret").command("restart_manual")
            until("command") { pi.output.any { it == "WEB COMMAND /restart ['MANU']" } }
        }
        for (bad in listOf("a/b", "a@b", "a:80", "a b", "-a", "", "a?x", "a#x")) assertFalse(bad, PlainWeb.isHost(bad))
        for (good in listOf("192.0.2.7", "pwnagotchi.local", "fd00::1")) assertTrue(good, PlainWeb.isHost(good))
    }

    @Test fun `PwnDroid plugin protocol, against an independent WebSocket client`() {
        val port = ServerSocket(0).use { it.localPort }
        val seen = LinkedBlockingQueue<String>()
        val got = LinkedBlockingQueue<String>()
        var open = true
        val local = InetAddress.getByName("127.0.0.1")
        val server = PwnDroidServer({ open }, port) { _, m -> seen += m.toString() }
        server.listenOn(setOf(local))
        val listener = object : WebSocket.Listener {
            override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                got += data.toString()
                ws.request(1)
                return null
            }
        }
        fun connect() = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:$port"), listener).get(5, TimeUnit.SECONDS)
        try {
            val ws = connect()
            until("client") { server.connected }
            server.send("""{"Latitude":48.0,"Longitude":2.0,"Altitude":35.0}""")
            assertEquals("""{"Latitude":48.0,"Longitude":2.0,"Altitude":35.0}""", got.poll(5, TimeUnit.SECONDS))
            ws.sendText("""{"type":"handshake","filename":"x.pcapng","essid":"ExampleNet"}""", true).get()
            assertTrue(seen.poll(5, TimeUnit.SECONDS)!!.contains("handshake"))
            ws.abort()
            open = false
            assertThrows(java.util.concurrent.ExecutionException::class.java) { connect() }
        } finally {
            server.close()
        }
    }

    @Test fun `plain HTTP stays on private addresses`() {
        for (near in listOf("192.168.44.1", "10.0.0.2", "172.20.0.1", "169.254.1.1", "100.100.1.1", "fd00::1", "fe80::1")) {
            assertTrue(near, PlainWeb.isNear(InetAddress.getByName(near)))
        }
        for (far in listOf("192.0.2.7", "203.0.113.1", "100.63.0.1", "100.128.0.1", "2001:db8::1")) {
            assertFalse(far, PlainWeb.isNear(InetAddress.getByName(far)))
        }
        assertThrows(IOException::class.java) { PlainWeb("192.0.2.7", null, null) { true }.face() }
    }

    @Test fun `a client that never reads does not delay positions`() {
        val port = ServerSocket(0).use { it.localPort }
        val server = NmeaServer({ true }, port)
        server.listenOn(setOf(InetAddress.getByName("127.0.0.1")))
        java.net.Socket("127.0.0.1", port).use { stuck ->
            java.net.Socket("127.0.0.1", port).use { good ->
                good.soTimeout = 5000
                val fix = Fix(48.0, 2.0, 35.0, 4f, 0f, "2026-01-01T12:00:00Z", 0)
                val reader = good.getInputStream().bufferedReader()
                until("both clients") { server.send(fix); reader.ready() }
                val start = System.nanoTime()
                repeat(200_000) { server.send(fix) }
                assertTrue("blocked", System.nanoTime() - start < 10_000_000_000L)
                assertTrue(reader.readLine().startsWith("\$GPGGA"))
                assertFalse(stuck.isClosed)
            }
        }
        server.listenOn(emptySet())
    }

    private object Sample0 {
        val saved = Saved(
            listOf(
                Device("0011223344556677", "a\"b", "ff", starts = listOf(1, 2)),
                Device("plain-x", "x", address = "192.0.2.7", web = true, webUser = "u", webPassword = "aa", pwnDroid = true),
            ),
            Settings(true, false, 10, false, true, true, true, true, true, true, true, Shade.DARK), "plain-x",
        )
    }

    @Test fun `satellites win, the system's estimate fills the silence`() {
        val c = Choice(silentMs = 45_000)
        assertTrue("nothing else yet", c.take(false, 1_000))
        assertTrue(c.take(true, 10_000))
        assertFalse(c.take(false, 30_000))
        assertTrue(c.take(true, 40_000))
        assertFalse(c.take(false, 80_000))
        assertTrue("satellites lost", c.take(false, 90_000))
    }

    @Test fun `the same news is told once and the list stays short`() {
        var live = Live()
        repeat(3) { live = live.note(EventKind.LOST, "a", "pi", 1) }
        assertEquals(1, live.events.size)
        assertEquals(1, live.unseen)
        repeat(200) { live = live.note(EventKind.CAPTURE, "a", "net", 2, it.toString()) }
        assertEquals(50, live.events.size)
        assertEquals("199", live.events.first().captureId)
        assertEquals(50, live.events.map { it.id }.distinct().size)
    }
}
