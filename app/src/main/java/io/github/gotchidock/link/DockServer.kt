package io.github.gotchidock.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** Paired Pis, as the server needs them. */
interface DeviceBook {
    /** SHA-256 of the token of device [id], or null. */
    fun tokenHash(id: String): ByteArray?
    fun paired(id: String, name: String, tokenHash: ByteArray)
}

interface DockListener {
    fun connected(session: DockSession)
    fun disconnected(session: DockSession)
    fun message(session: DockSession, message: JsonObject)
    fun listening(addresses: Set<InetAddress>, failed: Set<InetAddress>) {}
}

sealed interface Pairing {
    data object Closed : Pairing
    data object Waiting : Pairing
    data class NeedsCode(val seconds: Int) : Pairing
    data object Checking : Pairing
    data class WrongCode(val left: Int) : Pairing
    data class Locked(val seconds: Int) : Pairing
    data object Refused : Pairing
    data object Expired : Pairing
    data class Done(val id: String, val name: String) : Pairing
}

/**
 * Accepts Pis over TLS 1.3 on chosen local addresses only.
 * [certHash] is the SHA-256 of the certificate [ssl] presents.
 */
class DockServer(
    private val ssl: SSLContext,
    private val certHash: ByteArray,
    private val book: DeviceBook,
    private val listener: DockListener,
    val port: Int = DEFAULT_PORT,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(64))
    private val sockets = ConcurrentHashMap<InetAddress, ServerSocket>()
    /** Counted per local address, so a crowded Wi-Fi network cannot take the places of the USB cable. */
    private val perLocal = ConcurrentHashMap<InetAddress, Int>()
    private val perPeer = ConcurrentHashMap<InetAddress, Int>()
    private val sessions = ConcurrentHashMap<Pair<String, String>, DockSession>()

    private val _pairing = MutableStateFlow<Pairing>(Pairing.Closed)
    val pairing: StateFlow<Pairing> = _pairing
    private val pairingLock = Any()
    private var pairingSession: DockSession? = null
    @Volatile private var code: CompletableDeferred<String>? = null

    @Synchronized
    fun listenOn(addresses: Set<InetAddress>) {
        for (gone in sockets.keys - addresses) sockets.remove(gone)?.close()
        val failed = mutableSetOf<InetAddress>()
        for (address in addresses - sockets.keys) {
            require(!address.isAnyLocalAddress)
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(address, port), 4)
                sockets[address] = server
                scope.launch { accept(server) }
            } catch (_: IOException) {
                failed += address
            }
        }
        listener.listening(sockets.keys.toSet(), failed)
    }

    private suspend fun accept(server: ServerSocket) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                if (server.isClosed) return
                delay(500)
                continue
            }
            admit(socket)
        }
    }

    /** Opens the connection from this side, for a Pi configured with `listen = true`. */
    suspend fun dial(address: InetSocketAddress): Boolean {
        val socket = Socket()
        try {
            socket.connect(address, 5000)
        } catch (_: IOException) {
            socket.close()
            return false
        }
        admit(socket)?.join()
        return true
    }

    private fun admit(socket: Socket): Job? {
        val peer = socket.inetAddress
        val local = socket.localAddress
        val total = perLocal.merge(local, 1, Int::plus)!!
        val same = perPeer.merge(peer, 1, Int::plus)!!
        fun leave() {
            perLocal.compute(local) { _, n -> if (n == null || n <= 1) null else n - 1 }
            perPeer.compute(peer) { _, n -> if (n == null || n <= 1) null else n - 1 }
            socket.close()
        }
        if (total > MAX_CONNECTIONS || same > MAX_PER_PEER) {
            leave()
            return null
        }
        return scope.launch { runSession(socket) }.also { it.invokeOnCompletion { leave() } }
    }

    private suspend fun runSession(raw: Socket) {
        // Bounds the handshake and hello as a whole. Read timeouts alone allow one byte at a time.
        val session = DockSession(raw)
        val deadline = scope.launch {
            delay(HELLO_MS)
            raw.close()
        }
        try {
            raw.tcpNoDelay = true
            raw.soTimeout = HELLO_MS.toInt()
            val tls = ssl.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
            tls.useClientMode = false
            tls.enabledProtocols = arrayOf("TLSv1.3")
            tls.startHandshake()
            session.attach(tls)
            val hello = session.read(Wire.MAX_LINE_UNTRUSTED) ?: return
            if (hello.raw("t") != "hello") return session.refuse("bad_message")
            if (hello.integer("v", 1L..1000L) != PROTOCOL_VERSION.toLong()) return session.refuse("version")
            val id = hello.raw("id")?.takeIf(ID::matches) ?: return session.refuse("bad_message")
            val role = hello.raw("role")?.takeIf { it == "plugin" || it == "boot" } ?: return session.refuse("bad_message")
            val token = hello.raw("token")
            if (token == null) {
                if (role != "plugin") return session.refuse("bad_message")
                pair(session, id, deadline)
                return
            }
            val known = book.tokenHash(id)
            val given = sha256(token.toByteArray())
            if (known == null || !MessageDigest.isEqual(given, known)) return session.refuse("unknown_device")
            deadline.cancel()
            session.deviceId = id
            session.role = role
            serve(session)
        } catch (_: IOException) {
        } catch (_: ProtocolException) {
        } finally {
            deadline.cancel()
            session.close()
        }
    }

    private suspend fun serve(session: DockSession) {
        val key = session.deviceId to session.role
        sessions.put(key, session)?.close()
        val writer = scope.launch { session.writeLoop() }
        val beat = scope.launch {
            while (isActive) {
                delay(PING_MS)
                session.send("ping")
            }
        }
        try {
            session.socket.soTimeout = SILENCE_MS
            session.send("welcome", "v" to PROTOCOL_VERSION)
            listener.connected(session)
            var windowStart = System.nanoTime()
            var count = 0
            while (true) {
                val message = session.read(Wire.MAX_LINE) ?: break
                val now = System.nanoTime()
                if (now - windowStart > 10_000_000_000L) {
                    windowStart = now
                    count = 0
                    session.received = 0
                }
                if (++count > MAX_MESSAGES_PER_10_S || session.received > MAX_BYTES_PER_10_S) throw ProtocolException("too many messages")
                listener.message(session, message)
            }
        } finally {
            beat.cancel()
            writer.cancel()
            sessions.remove(key, session)
            listener.disconnected(session)
        }
    }

    // ---- pairing

    fun openPairing() = synchronized(pairingLock) {
        pairingSession?.close()
        pairingSession = null
        _pairing.value = Pairing.Waiting
    }

    fun closePairing() = synchronized(pairingLock) {
        pairingSession?.close()
        pairingSession = null
        _pairing.value = Pairing.Closed
    }

    fun submitCode(value: String) {
        code?.complete(value)
    }

    private suspend fun pair(session: DockSession, id: String, deadline: Job) {
        synchronized(pairingLock) {
            if (_pairing.value == Pairing.Closed || pairingSession != null) null else session.also { pairingSession = it }
        } ?: return session.refuse(if (_pairing.value == Pairing.Closed) "not_pairing" else "busy")
        fun show(state: Pairing) = synchronized(pairingLock) {
            if (pairingSession === session) _pairing.value = state
        }
        try {
            session.write(Wire.encode("pair_request"))
            val challenge = session.read(Wire.MAX_LINE_UNTRUSTED) ?: return
            if (challenge.raw("t") == "error") {
                show(
                    when (challenge.raw("code")) {
                        "locked" -> Pairing.Locked(challenge.integer("wait", 1L..3600L)?.toInt() ?: 600)
                        else -> Pairing.Refused
                    },
                )
                return
            }
            if (challenge.raw("t") != "pair_challenge") return
            val salt = challenge.raw("salt")?.unhex()?.takeIf { it.size == 16 } ?: return
            val publicB = challenge.raw("B")?.takeIf { HEX_INT.matches(it) }?.let { BigInteger(it, 16) } ?: return
            val ttl = challenge.integer("ttl", 10L..PAIR_S)?.toInt() ?: return
            deadline.cancel()
            session.socket.soTimeout = (ttl + 30) * 1000
            // Reading ahead also notices a Pi that hangs up while the user looks for the code.
            val next = scope.async { readOrNull(session) }
            val answer = CompletableDeferred<String>()
            code = answer
            show(Pairing.NeedsCode(ttl))
            val typed = withTimeoutOrNull(ttl * 1000L) {
                select {
                    answer.onAwait { it }
                    next.onAwait { null }
                }
            }
            code = null
            if (typed == null) {
                show(Pairing.Expired)
                return
            }
            show(Pairing.Checking)
            val proof = PairingProof(typed, salt, publicB, certHash)
            session.write(Wire.encode("pair_proof", "A" to proof.publicA.toString(16), "M" to proof.mine.hex()))
            val reply = withTimeoutOrNull(20_000) { next.await() }
            if (reply?.raw("t") == "error") {
                show(
                    if (reply.raw("code") == "bad_code") {
                        Pairing.WrongCode(reply.integer("left", 0L..10L)?.toInt() ?: 0)
                    } else {
                        Pairing.Expired
                    },
                )
                return
            }
            val token = reply?.raw("token")?.takeIf(TOKEN::matches)
            val confirmed = reply?.raw("M")?.unhex()?.let(proof::accepts) == true
            if (token == null || !confirmed) {
                show(Pairing.WrongCode(0))
                return
            }
            val name = reply.text("name", 40).orEmpty().ifBlank { "pwnagotchi" }
            book.paired(id, name, sha256(token.toByteArray()))
            session.write(Wire.encode("pair_done"))
            show(Pairing.Done(id, name))
            // The Pi closes once it has stored the phone.
            session.socket.soTimeout = 5000
            readOrNull(session)
        } finally {
            code = null
            synchronized(pairingLock) {
                if (pairingSession === session) {
                    pairingSession = null
                    if (_pairing.value is Pairing.NeedsCode || _pairing.value == Pairing.Checking) {
                        _pairing.value = Pairing.Waiting
                    }
                }
            }
        }
    }

    private fun readOrNull(session: DockSession): JsonObject? = try {
        session.read(Wire.MAX_LINE_UNTRUSTED)
    } catch (_: IOException) {
        null
    } catch (_: ProtocolException) {
        null
    }

    fun disconnect(id: String) {
        sessions.filterKeys { it.first == id }.values.forEach(DockSession::close)
    }

    fun close() {
        synchronized(this) {
            sockets.values.forEach(ServerSocket::close)
            sockets.clear()
        }
        closePairing()
        sessions.values.forEach(DockSession::close)
        scope.cancel()
    }

    companion object {
        const val MAX_CONNECTIONS = 8
        const val MAX_PER_PEER = 3
        const val HELLO_MS = 10_000L
        const val PING_MS = 15_000L
        const val SILENCE_MS = 45_000
        const val MAX_MESSAGES_PER_10_S = 2000
        const val MAX_BYTES_PER_10_S = 128L * 1024 * 1024
        const val PAIR_S = 180L
        private val ID = Regex("[0-9a-f]{16}")
        private val TOKEN = Regex("[0-9a-f]{64}")
        private val HEX_INT = Regex("[0-9a-f]{1,768}")
    }
}

/** One authenticated connection, or one being authenticated. */
class DockSession internal constructor(private val raw: Socket) {
    lateinit var socket: SSLSocket
        private set
    private lateinit var reader: LineReader
    private val outbox = Channel<ByteArray>(64)
    var deviceId = ""
        internal set
    var role = ""
        internal set
    val peer: InetAddress = raw.inetAddress
    val local: InetAddress = raw.localAddress

    internal fun attach(tls: SSLSocket) {
        socket = tls
        reader = LineReader(tls.inputStream)
    }

    internal var received = 0L

    internal fun read(limit: Int): JsonObject? = reader.next(limit)?.let {
        received += it.size
        Wire.decode(it)
    }

    /** Queues a message. A peer that stops reading loses its connection, not our memory. */
    fun send(type: String, vararg fields: Pair<String, Any?>) {
        if (outbox.trySend(Wire.encode(type, *fields)).isFailure) close()
    }

    internal suspend fun writeLoop() {
        try {
            for (message in outbox) write(message)
        } catch (_: IOException) {
            close()
        }
    }

    internal fun write(message: ByteArray) {
        socket.outputStream.write(message)
        socket.outputStream.flush()
    }

    fun close() {
        outbox.close()
        raw.close()
    }

    internal fun refuse(code: String) {
        try {
            write(Wire.encode("error", "code" to code))
            // Lets the peer read the reason before the reset.
            socket.shutdownOutput()
            socket.soTimeout = 1000
            while (reader.next(Wire.MAX_LINE_UNTRUSTED) != null) continue
        } catch (_: IOException) {
        } catch (_: ProtocolException) {
        }
    }
}
