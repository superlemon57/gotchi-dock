package io.github.gotchidock

import io.github.gotchidock.link.BootProgress
import io.github.gotchidock.link.Capture
import io.github.gotchidock.link.DockServer
import io.github.gotchidock.link.DockSession
import io.github.gotchidock.link.LineReader
import io.github.gotchidock.link.LogBatch
import io.github.gotchidock.link.Pairing
import io.github.gotchidock.link.PiStatus
import io.github.gotchidock.link.ProtocolException
import io.github.gotchidock.link.Srp
import io.github.gotchidock.link.Wire
import io.github.gotchidock.link.bytes
import io.github.gotchidock.link.flag
import io.github.gotchidock.link.integer
import io.github.gotchidock.link.objects
import io.github.gotchidock.link.plain
import io.github.gotchidock.link.raw
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Random

private val EVENT = Regex("event (\\d+) for")

class LinkTest {
    @Test
    fun `pair, reconnect, receive the position and answer requests`() = TestPhone().use { phone ->
        FakeGotchi(phone.port, "--every", "1").use { pi ->
            phone.pair(pi)
            val session = phone.sessions.first()
            session.send("gps", "lat" to 48.0, "lon" to 2.0, "alt" to 35.0, "acc" to 4.0, "age" to 100L, "time" to "2026-01-01T00:00:00Z")
            until("position printed by the Pi") { pi.output.any { it == "POSITION lat=48.0 lon=2.0 acc=4.0" } }
            until("a located capture") {
                phone.of("capture").any { Capture.of(it["item"] as kotlinx.serialization.json.JsonObject)?.latitude == 48.0 }
            }
            until("face") { phone.of("face").isNotEmpty() }
            assertEquals("89504e47", phone.of("face").first().bytes("png")!!.take(4).joinToString("") { "%02x".format(it) })
            assertEquals("testgotchi", PiStatus.of(phone.of("status").first()).name)
            session.send("captures", "id" to 7, "offset" to 0)
            until("capture list") { phone.of("reply").isNotEmpty() }
            assertTrue(phone.of("reply").first().objects("items", 100).mapNotNull(Capture::of).size >= 5)
        }
    }

    @Test
    fun `wrong code is refused and the right one still works`() = TestPhone().use { phone ->
        FakeGotchi(phone.port).use { pi ->
            phone.server.openPairing()
            until("code request") { phone.server.pairing.value is Pairing.NeedsCode }
            phone.server.submitCode("%06d".format((pi.code().toInt() + 1) % 1_000_000))
            until("refusal") { phone.server.pairing.value == Pairing.WrongCode(2) }
            assertTrue(phone.tokens.isEmpty())
            until("second request") { phone.server.pairing.value is Pairing.NeedsCode }
            phone.server.submitCode(pi.code(1))
            until("paired") { phone.server.pairing.value is Pairing.Done }
        }
    }

    @Test
    fun `nothing pairs while pairing is closed`() = TestPhone().use { phone ->
        FakeGotchi(phone.port).use { pi ->
            until("a refused attempt") { pi.output.any { "not_pairing" in it } }
            assertTrue(phone.messages.isEmpty() && phone.sessions.isEmpty())
        }
    }

    @Test
    fun `removing a device cuts it and lets it pair again`() = TestPhone().use { phone ->
        FakeGotchi(phone.port).use { pi ->
            phone.pair(pi)
            phone.tokens.clear()
            phone.server.disconnect(phone.sessions.first().deviceId)
            until("the Pi to be told") { pi.output.any { "unknown_device" in it } }
            phone.server.openPairing()
            until("new code") { phone.server.pairing.value is Pairing.NeedsCode }
        }
    }

    @Test
    fun `a compromised Pi cannot break the server`() = TestPhone().use { phone ->
        FakeGotchi(phone.port, "--hostile").use { pi ->
            phone.pair(pi)
            until("several broken sessions") { pi.output.count { it.contains("connected") } >= 3 }
        }
        FakeGotchi(phone.port).use { other ->
            phone.messages.clear()
            phone.sessions.clear()
            phone.pair(other)
            until("a status") { phone.of("status").any { PiStatus.of(it).name == "testgotchi" } }
        }
    }

    @Test
    fun `restart asked from the phone is followed until the Pi is back`() = TestPhone().use { phone ->
        FakeGotchi(phone.port, "--boot", "3").use { pi ->
            phone.pair(pi)
            phone.sessions.first().send("cmd", "id" to 1, "do" to "reboot")
            until("boot session") { phone.sessions.any { it.role == "boot" } }
            until("progress") { phone.of("boot").size >= 2 }
            assertEquals(94, BootProgress.of(phone.of("boot").last()).total)
            until("the plugin again") { phone.sessions.any { it.role == "plugin" } }
            assertEquals("true", phone.of("reply").first()["ok"].toString())
        }
    }

    @Test
    fun `failed service is reported`() = TestPhone().use { phone ->
        FakeGotchi(phone.port, "--boot", "2", "--fail").use { pi ->
            phone.pair(pi)
            phone.sessions.first().send("cmd", "id" to 1, "do" to "reboot")
            until("failure") { phone.of("boot").any { BootProgress.of(it).failed == listOf("bettercap.service") } }
        }
    }

    @Test
    fun `log resumes after a cut without repeating or losing lines`() = TestPhone().use { phone ->
        FakeGotchi(phone.port, "--log-rate", "200", "--drop", "2").use { pi ->
            phone.pair(pi)
            fun numbers() = phone.of("log").flatMap { LogBatch.of(it).lines }.mapNotNull { EVENT.find(it)?.groupValues?.get(1)?.toInt() }
            var asked: DockSession? = null
            until("two cuts and more lines") {
                val session = phone.sessions.firstOrNull()
                if (session != null && session !== asked) {
                    asked = session
                    session.send("log_open", "src" to "pwnagotchi", "cursor" to phone.of("log").lastOrNull()?.let { LogBatch.of(it).cursor })
                }
                pi.output.count { it == "DROP" } >= 2 && numbers().size > 600
            }
            val seen = numbers()
            assertEquals(List(seen.size) { seen.first() + it }, seen)
        }
    }

    @Test
    fun `phone can open the connection to a listening Pi`() = TestPhone().use { phone ->
        val port = java.net.ServerSocket(0).use { it.localPort }
        FakeGotchi(port, "--listen").use { pi ->
            val target = InetSocketAddress("127.0.0.1", port)
            phone.server.openPairing()
            val dialler = kotlin.concurrent.thread(isDaemon = true) {
                kotlinx.coroutines.runBlocking {
                    while (phone.sessions.isEmpty()) {
                        phone.server.dial(target)
                        kotlinx.coroutines.delay(300)
                    }
                }
            }
            phone.pair(pi)
            until("status") { phone.of("status").isNotEmpty() }
            dialler.interrupt()
        }
    }

    @Test
    fun `rogue requests follow the fixed command list`() = TestPhone().use { phone ->
        FakeGotchi(phone.port).use { pi ->
            phone.pair(pi)
            val session = phone.sessions.first()
            fun reply(id: Int) = phone.of("reply").firstOrNull { it.integer("id", 0L..Int.MAX_VALUE.toLong()) == id.toLong() }
            session.send("captures", "id" to 1, "offset" to 0)
            until("capture list") { reply(1) != null }
            val item = reply(1)!!.objects("items", 100).mapNotNull(Capture::of).first().id

            session.send("rogue_status", "id" to 2)
            until("status reply") { reply(2) != null }
            val status = reply(2)!!
            assertTrue(status.flag("ok"))
            assertFalse(status.flag("active"))
            assertTrue(status.flag("available"))

            session.send("rogue_start", "id" to 3, "item" to item, "confirm" to false)
            until("refusal") { reply(3) != null }
            assertEquals("bad_request", reply(3)!!.raw("code"))

            session.send("rogue_start", "id" to 4, "item" to item, "confirm" to true)
            until("started") { reply(4) != null }
            assertTrue(reply(4)!!.flag("ok"))
            assertEquals(item, reply(4)!!.raw("item"))

            session.send("rogue_attack", "id" to 5, "item" to item, "action" to "deauth", "confirm" to true)
            until("busy") { reply(5) != null }
            assertEquals("busy", reply(5)!!.raw("code"))

            session.send("rogue_stop", "id" to 6)
            until("stopped") { reply(6) != null }
            assertTrue(reply(6)!!.flag("ok"))
            assertFalse(reply(6)!!.flag("active"))

            session.send("rogue_attack", "id" to 7, "item" to item, "action" to "assoc", "confirm" to true)
            until("assoc sent") { reply(7) != null }
            assertTrue(reply(7)!!.flag("ok"))

            session.send("rogue_attack", "id" to 8, "item" to item, "action" to "reboot", "confirm" to true)
            until("fixed actions") { reply(8) != null }
            assertEquals("bad_request", reply(8)!!.raw("code"))
        }
    }

    @Test
    fun `silent and flooding connections are dropped`() = TestPhone().use { phone ->
        val sockets = List(30) { Socket().apply { connect(InetSocketAddress("127.0.0.1", phone.port)) } }
        Thread.sleep(300)
        val alive = sockets.count { s ->
            s.soTimeout = 50
            try {
                s.getInputStream().read() != -1
            } catch (_: java.net.SocketTimeoutException) {
                true
            } catch (_: IOException) {
                false
            }
        }
        assertEquals(DockServer.MAX_PER_PEER, alive)
        // Trickled bytes must not extend the deadline.
        val began = System.nanoTime()
        try {
            while (true) {
                sockets[0].getOutputStream().write(22)
                Thread.sleep(200)
                check(System.nanoTime() - began < 15_000_000_000L) { "still open" }
            }
        } catch (_: IOException) {
        }
        FakeGotchi(phone.port).use { phone.pair(it) }
    }

    @Test
    fun `RFC 5054 appendix B`() {
        val n = BigInteger(
            "EEAF0AB9ADB38DD69C33F80AFA8FC5E86072618775FF3C0B9EA2314C9C256576D674DF7496EA81D3383B4813D692C6E0" +
                "E0D5D8E250B98BE48E495C1D6089DAD15DC7D7B46154D6B6CE8EF4AD69B15D4982559B297BCF1885C529F566660E57EC" +
                "68EDBC3C05726CC02FD4CBF4976EAA9AFD5138FE8376435B9FC61D2FC0EB06E3",
            16,
        )
        val srp = Srp(n, BigInteger.TWO, "SHA-1")
        val salt = BigInteger("BEB25379D1A8581EB5A727673A2441EE", 16).toByteArray().takeLast(16).toByteArray()
        val x = srp.x("alice", "password123", salt)
        assertEquals("94b7555aabe9127cc58ccf4993db6cf84d16c124", x.toString(16))
        val a = BigInteger("60975527035CF2AD1989806F0407210BC81EDC04E2762A56AFD529DDDA2D4393", 16)
        val b = BigInteger(
            "BD0C61512C692C0CB6D041FA01BB152D4916A1E77AF46AE105393011BAF38964DC46A0670DD125B95A981652236F99D9" +
                "B681CBF87837EC996C6DA04453728610D0C6DDB58B318885D7D82C7F8DEB75CE7BD4FBAA37089E6F9C6059F388838E7A" +
                "00030B331EB76840910440B1B27AAEAEEB4012B7D7665238A8E3FB004B117B58",
            16,
        )
        assertTrue(srp.secret(a, srp.public(a), b, x).toString(16).startsWith("b0dc82babcf30674ae450c0287745e79"))
        for (bad in listOf(BigInteger.ZERO, n, n * BigInteger.TWO, BigInteger.ONE.negate())) {
            assertThrows(ProtocolException::class.java) { srp.secret(a, srp.public(a), bad, x) }
        }
    }

    @Test
    fun `decoder survives mutated input`() {
        val random = Random(1)
        val seed = """{"t":"status","temp":47,"name":"a\"b","items":[{"id":"0011223344556677","gps":{"lat":1.5,"lon":2}}]}""".toByteArray()
        repeat(50_000) {
            val bytes = seed.copyOf(1 + random.nextInt(seed.size))
            repeat(random.nextInt(6)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            try {
                val m = Wire.decode(bytes)
                PiStatus.of(m)
                m.objects("items", 10).forEach { Capture.of(it) }
            } catch (_: ProtocolException) {
            }
        }
        assertThrows(ProtocolException::class.java) { Wire.decode(("{\"t\":" + "[".repeat(100_000)).toByteArray()) }
        assertThrows(ProtocolException::class.java) { LineReader(ByteArray(10_000).inputStream()).next(4096) }
    }

    @Test
    fun `hostile text is flattened`() {
        assertEquals("red name", plain("\u001b[31mred\u001b[0m\nname\u0000\u202e"))
        assertEquals(10, plain("x".repeat(1_000_000), 10).length)
        assertFalse(plain("a".repeat(9) + "\uD83D\uDE00", 10).last().isSurrogate())
        assertNotNull(Wire.decode(Wire.encode("ping")).raw("t"))
    }
}
