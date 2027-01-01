package io.github.gotchidock

import android.content.Context
import android.util.AtomicFile
import io.github.gotchidock.link.flag
import io.github.gotchidock.link.integer
import io.github.gotchidock.link.objects
import io.github.gotchidock.link.raw
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException

/**
 * A pwnagotchi. With [tokenHash] it is paired. Without it, it is a device reached in plain text at
 * [address] because the user allowed it.
 */
data class Device(
    val id: String,
    val name: String,
    val tokenHash: String? = null,
    /** Host name or address. For a paired device: where to connect when it listens. */
    val address: String? = null,
    val web: Boolean = false,
    val webUser: String? = null,
    /** Sealed by the Keystore. */
    val webPassword: String? = null,
    val pwnDroid: Boolean = false,
    /** Seconds each recent start took. */
    val starts: List<Long> = emptyList(),
) {
    val plain get() = tokenHash == null
    val typicalStart: Long? get() = starts.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
}

data class Settings(
    val enabled: Boolean = false,
    val gps: Boolean = true,
    val gpsSeconds: Int = 5,
    val keepAwake: Boolean = true,
    val network: Boolean = false,
    val nmea: Boolean = false,
    val mapTiles: Boolean = false,
    val hideContent: Boolean = false,
    val widgetScreen: Boolean = false,
    val biometricLock: Boolean = false,
    val orange: Boolean = false,
    val shade: Shade = Shade.AUTO,
)

enum class Shade { AUTO, LIGHT, DARK }

data class Saved(val devices: List<Device> = emptyList(), val settings: Settings = Settings(), val current: String? = null) {
    val device get() = devices.firstOrNull { it.id == current } ?: devices.firstOrNull()
}

class Store(file: File) {
    constructor(context: Context) : this(File(context.filesDir, "state.json"))

    private val file = AtomicFile(file)
    private val _saved = MutableStateFlow(load())
    val saved: StateFlow<Saved> = _saved

    @Synchronized
    fun update(change: (Saved) -> Saved) {
        val next = change(_saved.value)
        if (next == _saved.value) return
        _saved.value = next
        val out = file.startWrite()
        try {
            out.write(encode(next).toString().toByteArray())
            file.finishWrite(out)
        } catch (_: IOException) {
            file.failWrite(out)
        }
    }

    fun settings(change: (Settings) -> Settings) = update { it.copy(settings = change(it.settings)) }

    fun device(id: String, change: (Device) -> Device) =
        update { s -> s.copy(devices = s.devices.map { if (it.id == id) change(it) else it }) }

    private fun load(): Saved = try {
        decode(Json.parseToJsonElement(String(file.readFully())) as JsonObject)
    } catch (_: IOException) {
        Saved()
    } catch (_: IllegalArgumentException) {
        Saved()
    } catch (_: ClassCastException) {
        Saved()
    }

    companion object {
        private fun obj(vararg p: Pair<String, Any?>) = JsonObject(
            p.mapNotNull { (k, v) ->
                when (v) {
                    null -> null
                    is String -> k to JsonPrimitive(v)
                    is Boolean -> k to JsonPrimitive(v)
                    is Number -> k to JsonPrimitive(v)
                    is JsonElement -> k to v
                    else -> error("unsupported $k")
                }
            }.toMap(),
        )

        fun encode(s: Saved) = obj(
            "current" to s.current,
            "devices" to JsonArray(
                s.devices.map {
                    obj(
                        "id" to it.id, "name" to it.name, "token" to it.tokenHash, "address" to it.address,
                        "web" to it.web, "user" to it.webUser, "password" to it.webPassword,
                        "pwndroid" to it.pwnDroid, "starts" to JsonArray(it.starts.map(::JsonPrimitive)),
                    )
                },
            ),
            "settings" to s.settings.run {
                obj(
                    "enabled" to enabled, "gps" to gps, "gpsSeconds" to gpsSeconds, "keepAwake" to keepAwake,
                    "network" to network, "nmea" to nmea, "mapTiles" to mapTiles, "hideContent" to hideContent,
                    "widgetScreen" to widgetScreen, "biometricLock" to biometricLock, "orange" to orange,
                    "shade" to shade.name,
                )
            },
        )

        fun decode(o: JsonObject): Saved {
            val s = o["settings"] as? JsonObject ?: JsonObject(emptyMap())
            return Saved(
                current = o.raw("current"),
                devices = o.objects("devices", 100).mapNotNull {
                    Device(
                        id = it.raw("id") ?: return@mapNotNull null,
                        name = it.raw("name").orEmpty(),
                        tokenHash = it.raw("token"),
                        address = it.raw("address"),
                        web = it.flag("web"),
                        webUser = it.raw("user"),
                        webPassword = it.raw("password"),
                        pwnDroid = it.flag("pwndroid"),
                        starts = (it["starts"] as? JsonArray).orEmpty().mapNotNull { n -> (n as? JsonPrimitive)?.longOrNull },
                    )
                },
                settings = Settings(
                    enabled = s.flag("enabled"),
                    gps = "gps" !in s || s.flag("gps"),
                    gpsSeconds = s.integer("gpsSeconds", 1L..20L)?.toInt() ?: 5,
                    keepAwake = "keepAwake" !in s || s.flag("keepAwake"),
                    network = s.flag("network"),
                    nmea = s.flag("nmea"),
                    mapTiles = s.flag("mapTiles"),
                    hideContent = s.flag("hideContent"),
                    widgetScreen = s.flag("widgetScreen"),
                    biometricLock = s.flag("biometricLock"),
                    orange = s.flag("orange"),
                    shade = Shade.entries.firstOrNull { it.name == s.raw("shade") } ?: Shade.AUTO,
                ),
            )
        }
    }
}
