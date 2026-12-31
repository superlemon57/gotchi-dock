package io.github.gotchidock.link

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** SRP-6a from RFC 5054, phone side. The Pi side is in gotchidock.py. */
class Srp(
    val n: BigInteger = N3072,
    val g: BigInteger = BigInteger.valueOf(5),
    private val digest: String = "SHA-256",
) {
    private val size = (n.bitLength() + 7) / 8
    private val k = int(hash(pad(n), pad(g)))

    fun hash(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance(digest).run { parts.forEach(::update); digest() }

    fun pad(i: BigInteger): ByteArray {
        val raw = i.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(size - raw.size) + raw
    }

    fun x(user: String, password: String, salt: ByteArray): BigInteger =
        int(hash(salt, hash("$user:$password".toByteArray())))

    fun public(a: BigInteger): BigInteger = g.modPow(a, n)

    fun secret(a: BigInteger, publicA: BigInteger, publicB: BigInteger, x: BigInteger): BigInteger {
        if (publicB.signum() <= 0 || publicB >= n) throw ProtocolException("bad B")
        val u = int(hash(pad(publicA), pad(publicB)))
        if (u.signum() == 0) throw ProtocolException("bad u")
        return (publicB - k * g.modPow(x, n)).mod(n).modPow(a + u * x, n)
    }

    companion object {
        val N3072 = BigInteger(
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22" +
                "514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6" +
                "F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
                "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
                "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E8603" +
                "9B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
                "15728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7D" +
                "B3970F85A6E1E4C7ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864" +
                "D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E208E24FA074E5AB31" +
                "43DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF",
            16,
        )

        private fun int(b: ByteArray) = BigInteger(1, b)
    }
}

/** One use of a code: what the phone sends, and what the Pi must answer. */
class PairingProof(code: String, salt: ByteArray, publicB: BigInteger, certHash: ByteArray) {
    val publicA: BigInteger
    val mine: ByteArray
    private val theirs: ByteArray

    init {
        val srp = Srp()
        val a = BigInteger(256, SecureRandom()).setBit(255)
        publicA = srp.public(a)
        val secret = srp.secret(a, publicA, publicB, srp.x("gotchidock", code, salt))
        val key = SecretKeySpec(srp.hash(srp.pad(secret)), "HmacSHA256")
        val transcript = srp.hash(
            "gotchidock-pair-v1".toByteArray(), certHash, srp.pad(publicA), srp.pad(publicB), salt,
        )
        fun confirm(who: String) = Mac.getInstance("HmacSHA256").run {
            init(key)
            update(who.toByteArray())
            doFinal(transcript)
        }
        mine = confirm("phone")
        theirs = confirm("pi")
    }

    fun accepts(answer: ByteArray) = MessageDigest.isEqual(answer, theirs)
}

fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

private val HEX = Regex("[0-9a-f]*")

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

fun String.unhex(): ByteArray? =
    if (length % 2 == 0 && HEX.matches(this)) chunked(2).map { it.toInt(16).toByte() }.toByteArray() else null
