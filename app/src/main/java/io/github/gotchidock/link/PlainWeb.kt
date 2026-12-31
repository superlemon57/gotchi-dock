package io.github.gotchidock.link

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.Base64

/**
 * pwnagotchi's own web interface, in plain HTTP. The manifest lets the whole app use plain HTTP because
 * Android cannot filter addresses chosen at run time, so [allowed] is the filter. Nothing else in the
 * app opens an `http:` address.
 */
class PlainWeb(
    private val host: String,
    private val user: String?,
    private val password: String?,
    private val port: Int = 8080,
    private val allowed: (String) -> Boolean,
) {
    class Denied : IOException("password required")

    fun face(): ByteArray = open("/ui?t=${System.nanoTime()}").use { it.readUpTo(512 * 1024) }

    fun command(name: String) {
        val (path, mode) = when (name) {
            "reboot" -> "/reboot" to null
            "shutdown" -> "/shutdown" to null
            "restart_auto" -> "/restart" to "AUTO"
            "restart_manual" -> "/restart" to "MANU"
            else -> throw IllegalArgumentException(name)
        }
        val home = connect("/")
        val page = try {
            check(home)
            home.inputStream.readUpTo(256 * 1024).decodeToString()
        } finally {
            home.disconnect()
        }
        val token = csrf(page) ?: throw IOException("no form on the page")
        val cookie = home.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }
            .flatMap { it.value }.joinToString("; ") { it.substringBefore(';') }
            // The platform throws on other characters.
            .filter { it in ' '..'~' }.take(4096)
        val post = connect(path)
        try {
            post.requestMethod = "POST"
            post.doOutput = true
            post.setRequestProperty("Cookie", cookie)
            post.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            // Flask-WTF compares it with the host when present.
            post.setRequestProperty("Referer", "http://${authority(post.url.host.trim('[', ']'))}/")
            val body = "csrf_token=" + URLEncoder.encode(token, "UTF-8") + (mode?.let { "&mode=$it" } ?: "")
            post.outputStream.use { it.write(body.toByteArray()) }
            check(post)
        } finally {
            post.disconnect()
        }
    }

    /** The stock `logtail` plugin: the end of the log, then new text as it is written. */
    fun logStream(): InputStream = open("/plugins/logtail/stream")

    private fun authority(address: String) = (if (':' in address) "[$address]" else address) + ":$port"

    private fun connect(path: String): HttpURLConnection {
        if (!allowed(host)) throw IOException("plain HTTP is not allowed for this device")
        // Connecting to the checked address, not to the name again, keeps a second lookup from changing it.
        val address = InetAddress.getByName(host)
        if (!isNear(address)) throw IOException("plain HTTP only goes to private addresses")
        val url = URI("http://${authority(address.hostAddress!!.substringBefore('%'))}$path").toURL()
        return (url.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 4000
            readTimeout = 8000
            useCaches = false
            if (user != null) {
                val pair = "$user:${password.orEmpty()}".toByteArray()
                setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString(pair))
            }
        }
    }

    private fun check(connection: HttpURLConnection) {
        when (val code = connection.responseCode) {
            200 -> Unit
            401 -> throw Denied()
            else -> throw IOException("HTTP $code")
        }
    }

    private fun open(path: String): InputStream {
        val connection = connect(path)
        try {
            check(connection)
            return connection.inputStream
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
    }

    companion object {
        private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?|(?=.*:.*:)[0-9a-fA-F:]{2,39}")
        private val TOKEN = Regex("""name="csrf_token"\s+value="([^"]{1,300})"""")

        /** Rejects anything that could change the meaning of the URL. */
        fun isHost(text: String) = HOST.matches(text)

        /** Private, link-local and carrier-grade NAT ranges. The last one is used by mesh VPNs. */
        fun isNear(address: InetAddress): Boolean {
            val b = address.address
            fun byte(i: Int) = b[i].toInt() and 0xff
            return address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress ||
                b.size == 4 && byte(0) == 100 && byte(1) in 64..127 ||
                b.size == 16 && byte(0) and 0xfe == 0xfc
        }

        fun csrf(page: String) = TOKEN.find(page)?.groupValues?.get(1)

        private fun InputStream.readUpTo(limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val block = ByteArray(16 * 1024)
            val end = System.nanoTime() + 20_000_000_000L
            while (true) {
                if (System.nanoTime() > end) throw IOException("answer too slow")
                val n = read(block)
                if (n < 0) return out.toByteArray()
                if (out.size() + n > limit) throw IOException("answer too long")
                out.write(block, 0, n)
            }
        }
    }
}
