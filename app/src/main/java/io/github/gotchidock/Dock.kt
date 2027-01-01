package io.github.gotchidock

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.github.gotchidock.link.BootProgress
import io.github.gotchidock.link.Capture
import io.github.gotchidock.link.ConvertResult
import io.github.gotchidock.link.DeviceBook
import io.github.gotchidock.link.DockListener
import io.github.gotchidock.link.DockServer
import io.github.gotchidock.link.DockSession
import io.github.gotchidock.link.Fix
import io.github.gotchidock.link.Identity
import io.github.gotchidock.link.LocalLink
import io.github.gotchidock.link.LocalLinks
import io.github.gotchidock.link.Plugin
import io.github.gotchidock.link.LogBatch
import io.github.gotchidock.link.NmeaServer
import io.github.gotchidock.link.Pairing
import io.github.gotchidock.link.PiStatus
import io.github.gotchidock.link.PlainWeb
import io.github.gotchidock.link.PwnDroidServer
import io.github.gotchidock.link.RogueAttack
import io.github.gotchidock.link.RogueState
import io.github.gotchidock.link.Transport
import io.github.gotchidock.link.WifiScan
import io.github.gotchidock.link.bytes
import io.github.gotchidock.link.flag
import io.github.gotchidock.link.hex
import io.github.gotchidock.link.integer
import io.github.gotchidock.link.objects
import io.github.gotchidock.link.raw
import io.github.gotchidock.link.text
import io.github.gotchidock.link.unhex
import io.github.gotchidock.ui.title
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What is known about one connected pwnagotchi. */
data class PiLive(
    val transport: Transport,
    val plain: Boolean = false,
    val status: PiStatus? = null,
    val face: FaceImage? = null,
    /** Wall clock time of the last sign that [face] is current. */
    val faceAt: Long = 0,
)

enum class WebProblem { UNREACHABLE, PASSWORD }

data class Live(
    val running: Boolean = false,
    val pis: Map<String, PiLive> = emptyMap(),
    /** Last known content of devices that are not connected. */
    val last: Map<String, PiLive> = emptyMap(),
    val boot: Boot? = null,
    val links: Set<Transport> = emptySet(),
    val listening: Boolean = false,
    val usbPi: Boolean = false,
    val usbOther: Boolean = false,
    val fix: Fix? = null,
    val webProblem: WebProblem? = null,
    val localNetworkAllowed: Boolean = true,
    val captures: List<Capture>? = null,
    val capturesTotal: Int = 0,
    val convertAvailable: Boolean = false,
    val logs: List<LogLine> = emptyList(),
    val newCapture: Int = 0,
    val lastCapture: Capture? = null,
    val rogue: RogueState? = null,
    val wifi: WifiScan? = null,
    /** Newest first. */
    val events: List<Event> = emptyList(),
    val unseen: Int = 0,
)

/** The link, the position and everything received. One instance, alive while [DockService] runs. */
class Dock(private val context: Context, val store: Store) {
    private val _live = MutableStateFlow(Live())
    val live: StateFlow<Live> = _live
    private val _pairing = MutableStateFlow<Pairing>(Pairing.Closed)
    val pairing: StateFlow<Pairing> = _pairing

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val usb = context.getSystemService(UsbManager::class.java)
    private val sessions = ConcurrentHashMap<String, DockSession>()
    private val bootSessions = ConcurrentHashMap<String, DockSession>()
    private val requests = ConcurrentHashMap<Int, Request>()
    private class Request(val session: DockSession, val answer: CompletableDeferred<JsonObject>)
    private val requestIds = AtomicInteger()
    private var links = listOf<LocalLink>()
    @Volatile private var server: DockServer? = null
    @Volatile private var startAfterReboot = false
    private val faceTimes = ConcurrentHashMap<String, Long>()
    private val resolved = ConcurrentHashMap<String, InetAddress>()

    val gps = Gps(context, ::found)
    private val pwnDroid = PwnDroidServer(::isPwnDroid) { _, _ -> _live.update { it.copy(newCapture = it.newCapture + 1) } }
    private val nmea = NmeaServer({ peer -> sessions.values.any { it.peer == peer } })

    private val now get() = SystemClock.elapsedRealtime()

    // ---- life cycle

    @Synchronized
    fun start() {
        if (server != null) return
        _live.update { it.copy(running = true) }
        scope.launch { run() }
        ContextCompat.registerReceiver(context, usbEvents, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    @Synchronized
    fun stop() {
        if (!_live.value.running) return
        context.unregisterReceiver(usbEvents)
        scope.coroutineContext.cancelChildren()
        server?.close()
        server = null
        pwnDroid.close()
        nmea.listenOn(emptySet())
        gps.stop()
        sessions.clear()
        bootSessions.clear()
        _pairing.value = Pairing.Closed
        _live.update {
            Live(last = it.last + it.pis, events = it.events, unseen = it.unseen)
        }
    }

    private val usbEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readUsb()
    }

    private suspend fun run() {
        val tls = Identity.tls()
        val dock = DockServer(tls.context, tls.certHash, Book(), Listener())
        synchronized(this) {
            if (!_live.value.running) return dock.close()
            server = dock
        }
        scope.launch { dock.pairing.collect { _pairing.value = it } }
        scope.launch { dialLoop(dock) }
        scope.launch { webLoop() }
        while (scope.isActive) {
            look(dock)
            delay(1500)
        }
    }

    private suspend fun look(dock: DockServer) {
        val settings = store.saved.value.settings
        readUsb()
        val previous = links
        links = LocalLinks.current(cm).filter { it.transport != Transport.NETWORK || settings.network }
        val addresses: Set<InetAddress> = links.mapTo(mutableSetOf()) { it.address }
        if (links != previous) resolved.clear()
        dock.listenOn(addresses)
        val devices = store.saved.value.devices
        pwnDroid.listenOn(if (devices.any { it.pwnDroid }) addresses else emptySet())
        nmea.listenOn(if (settings.nmea) addresses else emptySet())
        val transports = links.mapTo(mutableSetOf()) { it.transport }
        val before = _live.value
        val appeared = transports - before.links - Transport.NETWORK
        _live.update { it.copy(links = transports, localNetworkAllowed = localNetworkAllowed(context)) }
        if (before.boot?.active == true) {
            if (transports.any { it != Transport.NETWORK }) boot { reach(BootStage.LINK, now) }
        } else if (appeared.isNotEmpty() && devices.any { !it.plain } && before.pis.isEmpty()) {
            follow(complete = false)
        }
        boot { tick(now) }
        updateGps(settings)
    }

    private fun readUsb() {
        val devices = usb.deviceList.values
        val pi = devices.any { it.isPi() }
        val before = _live.value
        _live.update { it.copy(usbPi = pi, usbOther = !pi && devices.isNotEmpty()) }
        if (pi && !before.usbPi && before.pis.isEmpty()) {
            if (before.boot?.active != true) follow(complete = false)
            boot { reach(BootStage.PI, now) }
        }
    }

    // ---- start tracking

    private fun boot(change: Boot.() -> Boot) = _live.update {
        val next = it.boot?.change()
        val broke = next?.end != it.boot?.end && (next?.end == BootEnd.FAILED || next?.end == BootEnd.TIMEOUT)
        val live = it.copy(boot = next)
        if (broke) live.news(EventKind.BOOT_FAILED, store.saved.value.device?.id) else live
    }

    private fun Live.news(kind: EventKind, id: String?): Live {
        // A device the user just removed is not news.
        val device = store.saved.value.devices.firstOrNull { it.id == id } ?: return this
        return note(kind, device.id, device.name, System.currentTimeMillis())
    }

    fun seen() = _live.update { it.copy(unseen = 0) }

    fun clearEvents() = _live.update { it.copy(events = emptyList(), unseen = 0) }

    private fun follow(complete: Boolean) {
        val typical = store.saved.value.device?.typicalStart
        _live.update { it.copy(boot = Boot(now, complete, typical)) }
    }

    /** The user says the Pi was just plugged in. */
    fun plugged() = follow(complete = true)

    fun cancelBoot() = _live.update { it.copy(boot = null) }

    private fun ready(id: String) {
        val boot = _live.value.boot ?: return
        if (boot.complete && boot.end == null) {
            store.device(id) { it.copy(starts = (it.starts + boot.seconds(now)).takeLast(5)) }
        }
        boot { reach(BootStage.READY, now) }
        scope.launch {
            delay(2500)
            _live.update { if (it.boot?.end == BootEnd.READY) it.copy(boot = null) else it }
        }
    }

    // ---- paired devices

    private inner class Book : DeviceBook {
        override fun tokenHash(id: String) =
            store.saved.value.devices.firstOrNull { it.id == id }?.tokenHash?.unhex()

        override fun paired(id: String, name: String, tokenHash: ByteArray) = store.update { s ->
            val old = s.devices.firstOrNull { it.id == id }
            val device = (old ?: Device(id, name)).copy(name = name, tokenHash = tokenHash.hex())
            s.copy(devices = s.devices.filter { it.id != id } + device, current = id)
        }
    }

    private inner class Listener : DockListener {
        override fun listening(addresses: Set<InetAddress>, failed: Set<InetAddress>) =
            _live.update { it.copy(listening = addresses.isNotEmpty()) }

        override fun connected(session: DockSession) {
            val id = session.deviceId
            if (session.role == "boot") {
                if (sessions[id] != null) return session.send("bye")
                bootSessions[id] = session
                if (_live.value.boot?.active != true) follow(complete = false)
                boot { reach(BootStage.NETWORK, now) }
                if (logsWanted != null) session.send("log_open", "src" to "system", "cursor" to logBuffer("system").cursor)
                return
            }
            sessions[id] = session
            bootSessions.remove(id)?.send("bye")
            val transport = links.firstOrNull { it.address == session.local }?.transport ?: Transport.NETWORK
            _live.update {
                val old = it.last[id]
                val live = it.copy(pis = it.pis + (id to PiLive(transport, status = old?.status, face = null)))
                if (id in it.pis) live else live.news(EventKind.CONNECTED, id)
            }
            val saved = store.saved.value
            if (_live.value.pis[saved.device?.id] == null) store.update { it.copy(current = id) }
            ready(id)
            _live.value.fix?.let { sendFix(session, it) }
            logsWanted?.let { session.send("log_open", "src" to it, "cursor" to logBuffer(it).cursor) }
        }

        override fun disconnected(session: DockSession) {
            val id = session.deviceId
            if (session.role == "boot") {
                bootSessions.remove(id, session)
                return
            }
            if (!sessions.remove(id, session)) return
            _live.update {
                val gone = it.copy(pis = it.pis - id, last = it.last + listOfNotNull(it.pis[id]?.let { p -> id to p })).news(EventKind.LOST, id)
                if (id == store.saved.value.device?.id) gone.copy(rogue = null, wifi = null) else gone
            }
            requests.values.filter { it.session === session }.forEach { it.answer.cancel() }
            if (startAfterReboot) {
                startAfterReboot = false
                follow(complete = true)
            }
        }

        override fun message(session: DockSession, message: JsonObject) {
            val id = session.deviceId
            when (message.raw("t")) {
                "status" -> {
                    val status = PiStatus.of(message)
                    // Once per connection: a Pi that changes its name all the time must not wear the flash.
                    val first = _live.value.pis[id]?.faceAt == 0L
                    pi(id) { copy(status = status, faceAt = System.currentTimeMillis()) }
                    if (first && status.name.isNotBlank()) store.device(id) { it.copy(name = status.name) }
                }
                "face" -> message.takeIf { now - (faceTimes.put(id, now) ?: 0) > 100 }?.bytes("png")?.let(FaceDecoder::decode)?.let { face ->
                    pi(id) { copy(face = face, faceAt = System.currentTimeMillis()) }
                }
                "pong" -> pi(id) { copy(faceAt = System.currentTimeMillis()) }
                "capture" -> (message["item"] as? JsonObject)?.let(Capture::of)?.let { item ->
                    if (id != store.saved.value.device?.id) return
                    _live.update {
                        val known = it.captures?.any { c -> c.id == item.id } == true
                        val live = it.copy(
                            captures = it.captures?.let { list -> (listOf(item) + list.filter { c -> c.id != item.id }).take(MAX_CAPTURES) },
                            capturesTotal = it.capturesTotal + if (known) 0 else 1,
                            newCapture = it.newCapture + if (known) 0 else 1,
                            lastCapture = if (known) it.lastCapture else item,
                        )
                        if (known) live else live.note(EventKind.CAPTURE, id, item.title(), System.currentTimeMillis(), item.id)
                    }
                }
                "log" -> if (id == store.saved.value.device?.id || session.role == "boot") addLogs(LogBatch.of(message))
                "boot" -> boot { progress(BootProgress.of(message), now) }
                "reply" -> message.integer("id", 0L..Int.MAX_VALUE.toLong())?.let { requests[it.toInt()] }
                    ?.takeIf { it.session === session }?.answer?.complete(message)
            }
        }
    }

    private fun pi(id: String, change: PiLive.() -> PiLive) = _live.update { live ->
        val old = live.pis[id] ?: return@update live
        live.copy(pis = live.pis + (id to old.change()))
    }

    fun openPairing() = server?.openPairing()
    fun closePairing() = server?.closePairing()
    fun submitCode(code: String) = server?.submitCode(code)

    fun select(id: String) {
        store.update { it.copy(current = id) }
        _live.update { it.copy(captures = null, capturesTotal = 0, logs = emptyList(), rogue = null, wifi = null, lastCapture = null) }
        buffers.clear()
    }

    /** The token hash goes first: from then on the Pi is a stranger. */
    fun remove(id: String) {
        val wasCurrent = store.saved.value.device?.id == id
        store.update { s -> s.copy(devices = s.devices.filter { it.id != id }, current = s.current.takeIf { it != id }) }
        server?.disconnect(id)
        _live.update {
            val gone = it.copy(pis = it.pis - id, last = it.last - id, captures = null, logs = emptyList())
            if (wasCurrent) gone.copy(rogue = null, wifi = null, lastCapture = null) else gone
        }
    }

    private suspend fun dialLoop(dock: DockServer) {
        while (true) {
            val saved = store.saved.value
            if (saved.settings.network) {
                val waiting = saved.devices.filter { !it.plain && it.address != null && !sessions.containsKey(it.id) }.mapNotNull { it.address }
                val asked = listOfNotNull(pairingAddress.takeIf { dock.pairing.value == Pairing.Waiting })
                for (address in (waiting + asked).distinct()) {
                    scope.launch {
                        val target = InetSocketAddress(address, dock.port)
                        if (!target.isUnresolved) dock.dial(target)
                    }
                }
            }
            delay(8000)
        }
    }

    /** Address typed in the assistant for a Pi that listens. */
    @Volatile var pairingAddress: String? = null

    // ---- requests

    private suspend fun requestAnswer(type: String, vararg fields: Pair<String, Any?>): JsonObject? {
        val session = sessions[store.saved.value.device?.id] ?: return null
        val id = requestIds.incrementAndGet()
        val answer = CompletableDeferred<JsonObject>()
        requests[id] = Request(session, answer)
        return try {
            session.send(type, "id" to id, *fields)
            withTimeoutOrNull(20_000) { answer.await() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (!answer.isCancelled) throw e
            null
        } finally {
            requests.remove(id)
        }
    }

    private suspend fun request(type: String, vararg fields: Pair<String, Any?>): JsonObject? =
        requestAnswer(type, *fields)?.takeIf { it.flag("ok") }

    private fun failed(answer: JsonObject?): String? =
        if (answer == null) "failed" else if (answer.flag("ok")) null else answer.text("code", 40) ?: "failed"

    suspend fun refreshRogue(item: String?) {
        val answer = if (item == null) requestAnswer("rogue_status") else requestAnswer("rogue_status", "item" to item)
        _live.update { it.copy(rogue = answer?.takeIf { reply -> reply.flag("ok") }?.let(RogueState::of)) }
    }

    suspend fun startRogue(capture: Capture, encrypted: Boolean, portal: Boolean): String? {
        val answer = requestAnswer("rogue_start", "item" to capture.id, "encrypted" to encrypted,
            "portal" to portal, "confirm" to true)
        failed(answer)?.let { return it }
        _live.update { it.copy(rogue = RogueState.of(answer!!)) }
        loadCaptures(false)
        return null
    }

    suspend fun stopRogue(): String? {
        val answer = requestAnswer("rogue_stop")
        failed(answer)?.let { return it }
        _live.update { it.copy(rogue = RogueState.of(answer!!)) }
        loadCaptures(false)
        return null
    }

    suspend fun attackRogue(capture: Capture, action: RogueAttack): String? {
        val answer = requestAnswer("rogue_attack", "item" to capture.id, "action" to action.code, "confirm" to true)
        failed(answer)?.let { return it }
        _live.update { it.copy(rogue = RogueState.of(answer!!)) }
        loadCaptures(false)
        return null
    }

    suspend fun scanWifi() {
        // A missing answer (no session yet, a timeout) still leaves the loading state,
        // so fall back to an unavailable scan instead of waiting for ever.
        val answer = requestAnswer("wifi_scan")
        _live.update { it.copy(wifi = if (answer?.flag("ok") == true) WifiScan.of(answer) else WifiScan()) }
    }

    suspend fun setWifiChannel(channel: Int): String? {
        val answer = requestAnswer("wifi_channel", "channel" to channel)
        failed(answer)?.let { return it }
        _live.update { it.copy(wifi = WifiScan.of(answer!!)) }
        return null
    }

    /** Fire and forget, on the app-lived scope, for callers with no scope of their own (a tile). */
    fun commandAsync(name: String) {
        scope.launch { command(name) }
    }

    suspend fun command(name: String): Boolean = withContext(Dispatchers.IO) {
        val device = store.saved.value.device ?: return@withContext false
        val done = if (sessions.containsKey(device.id)) {
            request("cmd", "do" to name) != null
        } else if (device.web) {
            try {
                web(device).command(name)
                true
            } catch (_: IOException) {
                false
            }
        } else {
            false
        }
        if (done && name != "shutdown" && name != "passive") {
            if (device.plain) follow(complete = true) else startAfterReboot = true
        }
        done
    }

    suspend fun listPlugins(): List<Plugin>? {
        val answer = requestAnswer("plugins_list")?.takeIf { it.flag("ok") } ?: return null
        return answer.objects("plugins", 100).mapNotNull(Plugin::of)
    }

    suspend fun togglePlugin(name: String, enabled: Boolean): String? {
        val answer = requestAnswer("plugin_toggle", "name" to name, "enabled" to enabled)
        return failed(answer)
    }

    suspend fun loadCaptures(more: Boolean = false) {
        val start = if (more) _live.value.captures?.size ?: 0 else 0
        val answer = request("captures", "offset" to start) ?: return
        val items = answer.objects("items", 100).mapNotNull(Capture::of)
        _live.update {
            val kept = if (more) it.captures.orEmpty() else emptyList()
            it.copy(
                captures = (kept + items).distinctBy(Capture::id).take(MAX_CAPTURES),
                capturesTotal = answer.integer("total", 0L..10_000_000L)?.toInt() ?: items.size,
                convertAvailable = answer.flag("convert"),
            )
        }
    }

    suspend fun saveCapture(capture: Capture, output: OutputStream): Boolean = withContext(Dispatchers.IO) {
        var offset = 0L
        while (true) {
            val answer = request("capture_get", "item" to capture.id, "offset" to offset) ?: return@withContext false
            val data = answer.bytes("data") ?: return@withContext false
            val size = answer.integer("size", 0L..(1L shl 40)) ?: return@withContext false
            output.write(data)
            offset += data.size
            if (offset >= size) return@withContext true
            if (data.isEmpty() || offset > MAX_EXPORT) return@withContext false
        }
        @Suppress("UNREACHABLE_CODE")
        false
    }

    suspend fun deleteCapture(capture: Capture): Boolean {
        if (request("capture_delete", "item" to capture.id) == null) return false
        _live.update { it.copy(captures = it.captures?.filter { c -> c.id != capture.id }, capturesTotal = maxOf(0, it.capturesTotal - 1)) }
        return true
    }

    suspend fun convertCapture(capture: Capture): ConvertResult {
        val answer = requestAnswer("capture_convert", "item" to capture.id)
        failed(answer)?.let { return ConvertResult.Failed(it) }
        // raw keeps the line breaks that text() would flatten; then keep only printable ASCII.
        val hashes = answer!!.raw("hashes").orEmpty().take(256 * 1024)
            .filter { it == '\n' || it in ' '..'~' }.trim()
        if (hashes.isEmpty()) return ConvertResult.Failed("no_hash")
        return ConvertResult.Ok(hashes, answer.integer("count", 0L..1_000_000L)?.toInt() ?: 0, answer.flag("truncated"))
    }

    // ---- logs

    private val buffers = ConcurrentHashMap<String, LogBuffer>()
    @Volatile private var logsWanted: String? = null
    private var logJob: Job? = null

    private fun logBuffer(source: String) = buffers.getOrPut(source) { LogBuffer() }

    private fun addLogs(batch: LogBatch) {
        if (batch.source != logsWanted && batch.source != "system") return
        val lines = logBuffer(batch.source).add(
            batch,
            { context.resources.getQuantityString(R.plurals.logs_lost, it.toInt(), it.toInt()) },
            context.getString(R.string.logs_gap),
        )
        if (batch.source == logsWanted || bootSessions.isNotEmpty()) _live.update { it.copy(logs = lines) }
    }

    /** Called while a screen shows the log, and with null when it no longer does. */
    fun watchLogs(source: String?) {
        logsWanted = source
        logJob?.cancel()
        val device = store.saved.value.device
        val session = sessions[device?.id]
        if (source == null) {
            session?.send("log_close")
            bootSessions.values.forEach { it.send("log_close") }
            return
        }
        _live.update { it.copy(logs = emptyList()) }
        if (session != null) {
            session.send("log_open", "src" to source, "cursor" to logBuffer(source).cursor)
        } else if (device?.web == true && source == "pwnagotchi") {
            logJob = scope.launch { webLogs(device) }
        }
        bootSessions.values.forEach { it.send("log_open", "src" to "system", "cursor" to logBuffer("system").cursor) }
    }

    // ---- plain web interface

    private fun web(device: Device) = PlainWeb(
        host = device.address ?: throw IOException("no address"),
        user = device.webUser,
        password = device.webPassword?.let(Identity::unseal),
        allowed = { host -> store.saved.value.devices.any { it.web && it.address == host } },
    )

    private suspend fun webLoop() {
        while (true) {
            val device = store.saved.value.device
            if (device?.address != null && device.web && !sessions.containsKey(device.id)) {
                try {
                    val face = FaceDecoder.decode(web(device).face())
                    if (face != null && !sessions.containsKey(device.id)) {
                        _live.update {
                            val old = it.pis[device.id] ?: PiLive(transportOf(device), plain = true)
                            val live = it.copy(
                                pis = it.pis + (device.id to old.copy(face = face, faceAt = System.currentTimeMillis())),
                                webProblem = null,
                            )
                            if (device.id in it.pis) live else live.news(EventKind.CONNECTED, device.id)
                        }
                        ready(device.id)
                    }
                } catch (e: IOException) {
                    val problem = if (e is PlainWeb.Denied) WebProblem.PASSWORD else WebProblem.UNREACHABLE
                    _live.update {
                        val lost = it.pis[device.id]
                        if (sessions.containsKey(device.id)) it
                        else {
                            val live = it.copy(pis = it.pis - device.id, webProblem = problem, last = it.last + listOfNotNull(lost?.let { p -> device.id to p }))
                            if (lost == null) live else live.news(EventKind.LOST, device.id)
                        }
                    }
                }
                delay(2000)
            } else {
                delay(1000)
            }
        }
    }

    private fun transportOf(device: Device): Transport {
        val peer = resolve(device) ?: return Transport.NETWORK
        return links.firstOrNull { sameSubnet(it.address, peer) }?.transport ?: Transport.NETWORK
    }

    private suspend fun webLogs(device: Device) {
        try {
            withContext(Dispatchers.IO) {
                web(device).logStream().bufferedReader().use { reader ->
                    val batch = mutableListOf<String>()
                    var sent = now
                    while (isActive) {
                        val line = reader.readLineLimited() ?: break
                        batch += io.github.gotchidock.link.plain(line)
                        if (batch.size >= 500 || now - sent > 200 || !reader.ready()) {
                            addLogs(LogBatch("pwnagotchi", batch.toList(), null, 0, false))
                            batch.clear()
                            sent = now
                        }
                    }
                }
            }
        } catch (_: IOException) {
            _live.update { it.copy(webProblem = WebProblem.UNREACHABLE) }
        }
    }

    private fun java.io.Reader.readLineLimited(): String? {
        val out = StringBuilder()
        while (true) {
            val c = read()
            if (c < 0) return if (out.isEmpty()) null else out.toString()
            if (c == '\n'.code) return out.toString()
            if (out.length < 4000) out.append(c.toChar())
        }
    }

    /** Looks for pwnagotchi's web port next to the phone on a shared cable or Bluetooth link. */
    suspend fun findWeb(): String? = withContext(Dispatchers.IO) {
        val near = LocalLinks.current(cm).filter { it.transport != Transport.NETWORK }
        val found = CompletableDeferred<String>()
        val jobs = near.flatMap { link -> neighbours(link.address) }.chunked(16).map { part ->
            launch {
                for (address in part) {
                    if (found.isCompleted) return@launch
                    try {
                        java.net.Socket().use { it.connect(InetSocketAddress(address, 8080), 250) }
                        found.complete(address.hostAddress!!)
                    } catch (_: IOException) {
                    }
                }
            }
        }
        jobs.forEach { it.join() }
        if (found.isCompleted) found.await() else null
    }

    fun addPlain(address: String, user: String?, password: String?, pwnDroid: Boolean) = store.update { s ->
        val device = Device(
            id = "plain-$address", name = address, address = address, web = true,
            webUser = user?.ifBlank { null }, webPassword = password?.ifBlank { null }?.let(Identity::seal), pwnDroid = pwnDroid,
        )
        s.copy(devices = s.devices.filter { it.id != device.id } + device, current = device.id)
    }

    private fun resolve(device: Device): InetAddress? {
        val host = device.address ?: return null
        return resolved[host] ?: try {
            InetAddress.getByName(host).also { resolved[host] = it }
        } catch (_: IOException) {
            null
        }
    }

    private fun isPwnDroid(peer: InetAddress) = store.saved.value.devices.any { it.pwnDroid && resolve(it) == peer }

    // ---- position

    private suspend fun updateGps(settings: Settings) = withContext(Dispatchers.Main) {
        if (settings.gps && (sessions.isNotEmpty() || pwnDroid.connected)) {
            gps.start(settings.gpsSeconds)
        } else {
            gps.stop()
            _live.update { if (it.fix == null) it else it.copy(fix = null) }
        }
    }

    private fun found(fix: Fix) {
        _live.update { it.copy(fix = fix) }
        scope.launch {
            sessions.values.forEach { sendFix(it, fix) }
            if (pwnDroid.connected) {
                pwnDroid.send(
                    buildJsonObject {
                        put("Latitude", fix.latitude)
                        put("Longitude", fix.longitude)
                        put("Altitude", fix.altitude ?: 0.0)
                    }.toString(),
                )
            }
            nmea.send(fix)
        }
    }

    private fun sendFix(session: DockSession, fix: Fix) = session.send(
        "gps", "lat" to fix.latitude, "lon" to fix.longitude, "alt" to fix.altitude, "acc" to fix.accuracy,
        "speed" to fix.speed, "time" to fix.time, "age" to maxOf(0L, now - fix.elapsed),
    )

    fun facts(way: Transport): Facts {
        val live = _live.value
        val saved = store.saved.value
        val pi = live.pis[saved.device?.id]
        return Facts(
            way = way, running = live.running, usbPi = live.usbPi, usbOther = live.usbOther, links = live.links,
            localNetworkAllowed = live.localNetworkAllowed, listening = live.listening, connected = pi != null,
            plainOnly = pi?.plain ?: (saved.device?.plain == true), paired = saved.devices.any { !it.plain },
            gpsWanted = saved.settings.gps, gpsAllowed = gps.allowed, gpsOn = gps.turnedOn, phoneFix = live.fix != null,
            piGps = pi?.status?.gps.orEmpty(),
        )
    }

    companion object {
        const val MAX_CAPTURES = 20_000
        const val MAX_EXPORT = 512L * 1024 * 1024

        @SuppressLint("InlinedApi")
        const val LOCAL_NETWORK = Manifest.permission.ACCESS_LOCAL_NETWORK

        fun localNetworkAllowed(context: Context) = Build.VERSION.SDK_INT < 37 ||
            context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

        fun neighbours(address: InetAddress): List<InetAddress> {
            val base = address.address
            return (1..254).filter { it != (base[3].toInt() and 0xff) }
                .map { InetAddress.getByAddress(byteArrayOf(base[0], base[1], base[2], it.toByte())) }
        }

        fun sameSubnet(a: InetAddress, b: InetAddress) =
            a.address.size == 4 && b.address.size == 4 && a.address.take(3) == b.address.take(3)
    }
}
