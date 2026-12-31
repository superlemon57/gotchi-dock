package io.github.gotchidock.link

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.abs

/** Sends NMEA sentences in plain text, for `gpsd tcp://phone:10110`. Only [approved] addresses are served. */
class NmeaServer(private val approved: (InetAddress) -> Boolean, private val port: Int = 10110) {
    private val servers = ConcurrentHashMap<InetAddress, ServerSocket>()
    private val clients = ConcurrentHashMap.newKeySet<PlainWriter>()

    @Synchronized
    fun listenOn(addresses: Set<InetAddress>) {
        for (gone in servers.keys - addresses) servers.remove(gone)?.close()
        for (address in addresses - servers.keys) {
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(address, port), 2)
                servers[address] = server
                thread(isDaemon = true, name = "nmea") {
                    while (!server.isClosed) {
                        try {
                            val socket = server.accept()
                            if (!approved(socket.inetAddress) || clients.size >= 4) socket.close() else clients += PlainWriter(socket)
                        } catch (_: IOException) {
                            if (!server.isClosed) Thread.sleep(500)
                        }
                    }
                }
            } catch (_: IOException) {
            }
        }
        if (addresses.isEmpty()) {
            clients.forEach(PlainWriter::close)
            clients.clear()
        }
    }

    fun send(fix: Fix) {
        val data = sentences(fix).toByteArray()
        for (client in clients) {
            if (approved(client.socket.inetAddress) && client.send(data)) continue
            clients -= client
            client.close()
        }
    }

    companion object {
        fun sentences(fix: Fix): String {
            val time = fix.time.substring(11, 19).replace(":", "") + ".00"
            val date = fix.time.substring(8, 10) + fix.time.substring(5, 7) + fix.time.substring(2, 4)
            val where = angle(fix.latitude, 2, "N", "S") + "," + angle(fix.longitude, 3, "E", "W")
            val hdop = "%.1f".format(Locale.ROOT, (fix.accuracy ?: 5f) / 5)
            val altitude = "%.1f".format(Locale.ROOT, fix.altitude ?: 0.0)
            val knots = "%.1f".format(Locale.ROOT, (fix.speed ?: 0f) * 1.943844)
            return seal("GPGGA,$time,$where,1,08,$hdop,$altitude,M,0.0,M,,") + seal("GPRMC,$time,A,$where,$knots,,$date,,,A")
        }

        private fun angle(value: Double, digits: Int, plus: String, minus: String): String {
            // Rounded as a whole so that 59.99999 minutes carries into the degrees.
            val units = Math.round(abs(value) * 600_000)
            return "%0${digits}d%02d.%04d,%s".format(
                Locale.ROOT, units / 600_000, units % 600_000 / 10_000, units % 10_000, if (value < 0) minus else plus,
            )
        }

        private fun seal(body: String) = "$%s*%02X\r\n".format(body, body.fold(0) { sum, c -> sum xor c.code })
    }
}
