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

data class Capture(
    val id: String,
    val name: String,
    val size: Long,
    val time: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val extension: String = ".pcapng",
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
            )
        }
    }
}

enum class RogueAttack(val code: String) { DEAUTH("deauth"), ASSOC("assoc") }

data class RogueState(val active: Boolean = false, val item: String? = null, val available: Boolean = false) {
    companion object {
        private val ID = Regex("[0-9a-f]{16}")

        fun of(m: JsonObject): RogueState {
            val active = m.flag("active")
            return RogueState(
                active = active,
                item = m.raw("item")?.takeIf(ID::matches)?.takeIf { active },
                available = m.flag("available"),
            )
        }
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
