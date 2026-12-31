package io.github.gotchidock.link

import kotlinx.serialization.json.JsonObject
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Compatibility with the PwnDroid plugin: a WebSocket server that sends positions in plain text.
 * The plugin has no authentication, so only addresses accepted by [approved] get an answer.
 */
class PwnDroidServer(
    private val approved: (InetAddress) -> Boolean,
    private val port: Int = 8080,
    private val message: (InetAddress, JsonObject) -> Unit,
) {
    private val servers = ConcurrentHashMap<InetAddress, ServerSocket>()
    private val clients = ConcurrentHashMap<InetAddress, PlainWriter>()
    val connected get() = clients.isNotEmpty()

    @Synchronized
    fun listenOn(addresses: Set<InetAddress>) {
        for (gone in servers.keys - addresses) servers.remove(gone)?.close()
        for (address in addresses - servers.keys) {
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(address, port), 2)
                servers[address] = server
                thread(isDaemon = true, name = "pwndroid") { accept(server) }
            } catch (_: IOException) {
                // Port 8080 is common. The diagnosis shows that nothing is connected.
            }
        }
    }

    private fun accept(server: ServerSocket) {
        while (!server.isClosed) {
            try {
                val socket = server.accept()
                val peer = socket.inetAddress
                if (!approved(peer)) {
                    socket.close()
                    continue
                }
                thread(isDaemon = true, name = "pwndroid-client") { serve(peer, socket) }
            } catch (_: IOException) {
                if (!server.isClosed) Thread.sleep(500)
            }
        }
    }

    private fun serve(peer: InetAddress, socket: Socket) {
        val writer = PlainWriter(socket)
        try {
            socket.soTimeout = 10_000
            val input = DataInputStream(socket.getInputStream().buffered())
            val key = handshake(input)
            writer.send(
                (
                    "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: ${acceptKey(key)}\r\n\r\n"
                    ).toByteArray(),
            )
            clients.put(peer, writer)?.close()
            socket.soTimeout = 60_000
            var windowStart = System.nanoTime()
            var count = 0
            while (true) {
                val now = System.nanoTime()
                if (now - windowStart > 10_000_000_000L) {
                    windowStart = now
                    count = 0
                }
                if (++count > MAX_FRAMES_PER_10_S) throw ProtocolException("too many frames")
                val (opcode, data) = readFrame(input)
                when (opcode) {
                    TEXT -> try {
                        // The plugin's messages use `type`, not `t`.
                        message(peer, Wire.decode("{\"t\":\"pwndroid\",".toByteArray() + data.copyOfRange(1, data.size)))
                    } catch (_: ProtocolException) {
                    } catch (_: IllegalArgumentException) {
                    }
                    PING -> writer.send(frame(PONG, data))
                    CLOSE -> return
                }
            }
        } catch (_: IOException) {
        } catch (_: ProtocolException) {
        } finally {
            clients.remove(peer, writer)
            writer.close()
        }
    }

    fun send(text: String) {
        val data = frame(TEXT, text.toByteArray())
        for ((peer, writer) in clients) if (approved(peer)) writer.send(data) else writer.close()
    }

    fun close() {
        listenOn(emptySet())
        clients.values.forEach(PlainWriter::close)
    }

    companion object {
        const val TEXT = 1
        const val CLOSE = 8
        const val PING = 9
        const val PONG = 10
        private const val MAX_FRAME = 64 * 1024
        private const val MAX_FRAMES_PER_10_S = 200

        fun acceptKey(key: String): String = Base64.getEncoder().encodeToString(
            java.security.MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
        )

        private fun handshake(input: InputStream): String {
            var key: String? = null
            val reader = LineReader(input)
            // The client sends nothing more until it is answered, so reading ahead is safe.
            repeat(40) {
                val line = reader.next(2048)?.decodeToString()?.trimEnd('\r') ?: throw IOException("closed")
                if (line.isEmpty()) return key ?: throw ProtocolException("not a WebSocket request")
                if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) key = line.substringAfter(':').trim().take(64)
            }
            throw ProtocolException("too many headers")
        }

        private fun readFrame(input: DataInputStream): Pair<Int, ByteArray> {
            val first = input.readUnsignedByte()
            val second = input.readUnsignedByte()
            if (first and 0x80 == 0 || first and 0x70 != 0) throw ProtocolException("unsupported frame")
            if (second and 0x80 == 0) throw ProtocolException("unmasked frame")
            val size = when (val n = second and 0x7f) {
                126 -> input.readUnsignedShort()
                127 -> throw ProtocolException("frame too long")
                else -> n
            }
            if (size > MAX_FRAME) throw ProtocolException("frame too long")
            val mask = ByteArray(4).also(input::readFully)
            val data = ByteArray(size).also(input::readFully)
            for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            return first and 0x0f to data
        }

        private fun frame(opcode: Int, data: ByteArray): ByteArray {
            val head = if (data.size < 126) {
                byteArrayOf((0x80 or opcode).toByte(), data.size.toByte())
            } else {
                byteArrayOf((0x80 or opcode).toByte(), 126, (data.size shr 8).toByte(), data.size.toByte())
            }
            return head + data
        }
    }
}
