package io.github.gotchidock

import io.github.gotchidock.link.DeviceBook
import io.github.gotchidock.link.DockListener
import io.github.gotchidock.link.DockServer
import io.github.gotchidock.link.DockSession
import io.github.gotchidock.link.Pairing
import io.github.gotchidock.link.raw
import io.github.gotchidock.link.sha256
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** tools/fake-gotchi in a subprocess: the real Python link code. */
class FakeGotchi(port: Int, vararg args: String) : AutoCloseable {
    val output = CopyOnWriteArrayList<String>()
    private val process = ProcessBuilder(
        listOf("python3", File(repo, "tools/fake-gotchi/fake_gotchi.py").path, "--port", "$port", *args) +
            if ("--listen" in args) emptyList() else listOf("--host", "127.0.0.1"),
    ).redirectErrorStream(true).start()

    init {
        Thread { process.inputStream.bufferedReader().forEachLine(output::add) }.apply { isDaemon = true }.start()
    }

    fun code(skip: Int = 0): String {
        until("pairing code") { output.count { it.startsWith("PAIRING CODE") } > skip }
        return output.filter { it.startsWith("PAIRING CODE") }[skip].takeLast(6)
    }

    override fun close() {
        process.destroy()
        process.waitFor()
    }

    companion object {
        val repo: String = System.getProperty("gotchidock.repo") ?: ".."
    }
}

fun until(what: String, seconds: Int = 20, test: () -> Boolean) {
    val end = System.nanoTime() + seconds * 1_000_000_000L
    while (!test()) {
        check(System.nanoTime() < end) { "timed out: $what" }
        Thread.sleep(20)
    }
}

/** A phone without Android: file-based key instead of the Keystore. */
class TestPhone : DeviceBook, DockListener, AutoCloseable {
    val tokens = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    val sessions = CopyOnWriteArrayList<DockSession>()
    val messages = CopyOnWriteArrayList<JsonObject>()
    val port = ServerSocket(0).use { it.localPort }
    val server: DockServer

    init {
        val store = identity
        val keys = KeyManagerFactory.getInstance("PKIX").apply { init(store, PASSWORD) }
        val ssl = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        server = DockServer(ssl, sha256(store.getCertificate("k").encoded), this, this, port)
        server.listenOn(setOf(InetAddress.getByName("127.0.0.1")))
    }

    fun pair(pi: FakeGotchi) {
        server.openPairing()
        until("code request") { server.pairing.value is Pairing.NeedsCode }
        server.submitCode(pi.code())
        until("paired") { server.pairing.value is Pairing.Done }
        until("connected") { sessions.isNotEmpty() }
    }

    fun of(type: String) = messages.filter { it.raw("t") == type }

    override fun tokenHash(id: String) = tokens[id]
    override fun paired(id: String, name: String, tokenHash: ByteArray) {
        tokens[id] = tokenHash
    }
    override fun connected(session: DockSession) {
        sessions += session
    }
    override fun disconnected(session: DockSession) {
        sessions -= session
    }
    override fun message(session: DockSession, message: JsonObject) {
        messages += message
    }
    override fun close() = server.close()

    companion object {
        private val PASSWORD = "testtest".toCharArray()
        private val identity: KeyStore by lazy {
            val file = File(Files.createTempDirectory("gd").toFile(), "k.p12")
            ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "k", "-keyalg", "EC",
                "-groupname", "secp256r1", "-dname", "CN=gotchidock", "-storetype", "PKCS12", "-keystore", file.path,
                "-storepass", String(PASSWORD),
            ).start().waitFor()
            KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD) } }
        }
    }
}
