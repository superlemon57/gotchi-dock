package io.github.gotchidock.link

import java.io.IOException
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import kotlin.concurrent.thread

/** Writes to one unencrypted client from its own thread, so a client that stops reading delays nobody else. */
internal class PlainWriter(val socket: Socket) {
    private val queue = ArrayBlockingQueue<ByteArray>(8)
    private val worker = thread(isDaemon = true, name = "plain-writer") {
        try {
            val output = socket.getOutputStream()
            while (true) output.write(queue.take())
        } catch (_: IOException) {
        } catch (_: InterruptedException) {
        } finally {
            socket.close()
        }
    }

    /** False when the client is gone or too slow. It is then closed. */
    fun send(data: ByteArray): Boolean {
        if (!socket.isClosed && queue.offer(data)) return true
        close()
        return false
    }

    fun close() {
        socket.close()
        worker.interrupt()
    }
}
