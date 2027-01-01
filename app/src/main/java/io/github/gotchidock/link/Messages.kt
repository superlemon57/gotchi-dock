package io.github.gotchidock.link

import kotlinx.serialization.json.JsonObject

data class PiStatus(
    val name: String,
    val face: String,
    val text: String,
    val mode: String,
    val channel: String,
    val aps: String,
    val session: String,
    val captures: Int,
    val epoch: Long?,
    val temperature: Int?,
    val memory: Double?,
    val uptimeSeconds: Long?,
    val gps: String,
    val version: String,
) {
    companion object {
        fun of(m: JsonObject) = PiStatus(
            name = m.text("name", 40).orEmpty(),
            face = m.text("face", 40).orEmpty(),
            text = m.text("text", 200).orEmpty(),
            mode = m.text("mode", 10).orEmpty(),
            channel = m.text("channel", 10).orEmpty(),
            aps = m.text("aps", 20).orEmpty(),
            session = m.text("session", 40).orEmpty(),
            captures = m.integer("captures", 0L..10_000_000L)?.toInt() ?: 0,
            epoch = m.integer("epoch", 0L..Int.MAX_VALUE.toLong()),
            temperature = m.number("temp", -50.0..200.0)?.toInt(),
            memory = m.number("mem", 0.0..1.0),
            uptimeSeconds = m.integer("uptime", 0L..10_000_000_000L),
            gps = m.text("gps", 10).orEmpty(),
            version = m.text("version", 20).orEmpty(),
        )
    }
}

/** How a captured network was secured, guessed by the Pi from its beacon. */
enum class NetworkKind(val code: String) {
    HOTSPOT("hotspot"), OPEN("open"), SECURE("secure"), ENTERPRISE("enterprise"), HIDDEN("hidden");

    companion object {
        fun of(code: String?) = entries.firstOrNull { it.code == code }
    }
}

data class Capture(
    val id: String,
    val name: String,
    val size: Long,
    val time: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val extension: String = ".pcapng",
    val kind: NetworkKind? = null,
) {
    companion object {
        private val ID = Regex("[0-9a-f]{16}")

        fun of(m: JsonObject): Capture? {
            val gps = m["gps"] as? JsonObject
            val lat = gps?.number("lat", -90.0..90.0)
            val lon = gps?.number("lon", -180.0..180.0)
            return Capture(
                id = m.raw("id")?.takeIf(ID::matches) ?: return null,
                name = m.text("name", 80).orEmpty(),
                size = m.integer("size", 0L..(1L shl 40)) ?: 0,
                time = m.integer("time", 0L..100_000_000_000L) ?: 0,
                latitude = lat.takeIf { lon != null },
                longitude = lon.takeIf { lat != null },
                extension = if (m.raw("ext") == ".pcap") ".pcap" else ".pcapng",
                kind = NetworkKind.of(m.raw("kind")),
            )
        }
    }
}

data class Plugin(val name: String, val enabled: Boolean, val running: Boolean) {
    companion object {
        private val NAME = Regex("[A-Za-z0-9_]{1,40}")

        fun of(m: JsonObject): Plugin? {
            val name = m.raw("name")?.takeIf(NAME::matches) ?: return null
            return Plugin(name, m.flag("enabled"), m.flag("running"))
        }
    }
}

/** The outcome of converting a capture to hashcat's 22000 format on the Pi. */
sealed interface ConvertResult {
    data class Ok(val hashes: String, val count: Int, val truncated: Boolean) : ConvertResult
    data class Failed(val code: String) : ConvertResult
}

enum class RogueAttack(val code: String) { DEAUTH("deauth"), ASSOC("assoc") }

data class RogueTarget(
    val visible: Boolean = false,
    val rssi: Int? = null,
    val channel: Int? = null,
    val clients: Int = 0,
    val handshake: Boolean = false,
) {
    companion object {
        fun of(m: JsonObject) = RogueTarget(
            visible = m.flag("visible"),
            rssi = m.integer("rssi", -150L..0L)?.toInt(),
            channel = m.integer("channel", 1L..253L)?.toInt(),
            clients = m.integer("clients", 0L..1000L)?.toInt() ?: 0,
            handshake = m.flag("handshake"),
        )
    }
}

/** A DHCP lease handed out by the evil twin. The id is an opaque hash, never a MAC. */
data class Lease(val id: String, val ip: String, val name: String) {
    companion object {
        private val ID = Regex("[0-9a-f]{16}")

        fun of(m: JsonObject): Lease? = Lease(
            id = m.raw("id")?.takeIf(ID::matches) ?: return null,
            ip = m.text("ip", 45).orEmpty(),
            name = m.text("name", 63).orEmpty(),
        )
    }
}

/** A credential a client typed into the captive portal, for an authorised test. */
data class Cred(val time: Long, val ip: String, val user: String, val password: String) {
    companion object {
        fun of(m: JsonObject): Cred? {
            val user = m.text("user", 128).orEmpty()
            val password = m.text("pass", 128).orEmpty()
            if (user.isEmpty() && password.isEmpty()) return null
            return Cred(
                time = m.integer("time", 0L..100_000_000_000L) ?: 0,
                ip = m.text("ip", 45).orEmpty(),
                user = user,
                password = password,
            )
        }
    }
}

data class RogueState(
    val active: Boolean = false,
    val item: String? = null,
    val available: Boolean = false,
    val encrypted: Boolean = false,
    val portal: Boolean = false,
    val portalAvailable: Boolean = false,
    val channels: List<Int> = emptyList(),
    val target: RogueTarget? = null,
    val twin: Boolean = false,
    val clients: List<Station> = emptyList(),
    val leases: List<Lease> = emptyList(),
    val queries: List<String> = emptyList(),
    val captured: List<Cred> = emptyList(),
) {
    companion object {
        private val ID = Regex("[0-9a-f]{16}")

        fun of(m: JsonObject): RogueState {
            val active = m.flag("active")
            return RogueState(
                active = active,
                item = m.raw("item")?.takeIf(ID::matches)?.takeIf { active },
                available = m.flag("available"),
                encrypted = active && m.flag("encrypted"),
                portal = active && m.flag("portal"),
                portalAvailable = m.flag("portal_available"),
                channels = m.ints("channels", 64, 1..253),
                target = (m["target"] as? JsonObject)?.let(RogueTarget::of),
                twin = active && m.flag("twin"),
                clients = m.objects("clients", 64).mapNotNull(Station::of).distinctBy(Station::id),
                leases = m.objects("leases", 64).mapNotNull(Lease::of).distinctBy(Lease::id),
                queries = m.texts("queries", 64),
                captured = m.objects("captured", 64).mapNotNull(Cred::of),
            )
        }
    }
}

/** One client seen on an access point. Its id is an opaque hash, never a MAC. */
data class Station(val id: String, val rssi: Int?, val vendor: String) {
    companion object {
        private val ID = Regex("[0-9a-f]{16}")

        fun of(m: JsonObject): Station? = Station(
            id = m.raw("id")?.takeIf(ID::matches) ?: return null,
            rssi = m.integer("rssi", -150L..0L)?.toInt(),
            vendor = m.text("vendor", 40).orEmpty(),
        )
    }
}

data class WifiAp(
    val id: String,
    val name: String,
    val channel: Int,
    val rssi: Int,
    val clients: Int,
    val secure: Boolean,
    val handshake: Boolean,
    val stations: List<Station> = emptyList(),
) {
    companion object {
        private val ID = Regex("[0-9a-f]{16}")

        fun of(m: JsonObject): WifiAp? = WifiAp(
            id = m.raw("id")?.takeIf(ID::matches) ?: return null,
            name = m.text("name", 80).orEmpty(),
            channel = m.integer("channel", 0L..253L)?.toInt() ?: 0,
            rssi = m.integer("rssi", -150L..0L)?.toInt() ?: 0,
            clients = m.integer("clients", 0L..1000L)?.toInt() ?: 0,
            secure = m.flag("secure"),
            handshake = m.flag("handshake"),
            stations = m.objects("stations", 64).mapNotNull(Station::of).distinctBy(Station::id),
        )
    }
}

data class WifiScan(
    val available: Boolean = false,
    val running: Boolean = false,
    val channels: List<Int> = emptyList(),
    val aps: List<WifiAp> = emptyList(),
) {
    companion object {
        fun of(m: JsonObject) = WifiScan(
            available = m.flag("available"),
            running = m.flag("running"),
            channels = m.ints("channels", 64, 1..253),
            aps = m.objects("aps", 64).mapNotNull(WifiAp::of).distinctBy(WifiAp::id),
        )
    }
}

enum class BootPhase { SERVICES, FAILED, READY }

data class BootProgress(
    val phase: BootPhase,
    val done: Int,
    val total: Int,
    val running: String?,
    val failed: List<String>,
) {
    companion object {
        fun of(m: JsonObject) = BootProgress(
            phase = when (m.raw("phase")) {
                "failed" -> BootPhase.FAILED
                "ready" -> BootPhase.READY
                else -> BootPhase.SERVICES
            },
            done = m.integer("done", 0L..100_000L)?.toInt() ?: 0,
            total = m.integer("total", 0L..100_000L)?.toInt() ?: 0,
            running = m.text("running", 80),
            failed = m.texts("failed", 20).map { it.take(80) },
        )
    }
}

data class LogBatch(val source: String, val lines: List<String>, val cursor: String?, val lost: Long, val gap: Boolean) {
    companion object {
        fun of(m: JsonObject) = LogBatch(
            source = m.text("src", 20).orEmpty(),
            lines = m.texts("lines", 5000),
            cursor = m.raw("cursor")?.take(300),
            lost = m.integer("lost", 0L..Int.MAX_VALUE.toLong()) ?: 0,
            gap = m.flag("gap"),
        )
    }
}

data class Fix(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double?,
    val accuracy: Float?,
    val speed: Float?,
    /** RFC 3339, UTC. */
    val time: String,
    /** `SystemClock.elapsedRealtime()` of the fix. */
    val elapsed: Long,
)
