package io.github.gotchidock.link

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.security.auth.x500.X500Principal

/** This phone's TLS key and the key that protects stored passwords. Neither leaves the Keystore. */
object Identity {
    private const val TLS = "link"
    private const val SECRETS = "secrets"
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    class Tls(val context: SSLContext, val certHash: ByteArray)

    @Synchronized
    fun tls(): Tls {
        if (!store.containsAlias(TLS)) createTlsKey()
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, null) }
        val context = SSLContext.getInstance("TLSv1.3").apply { init(keys.keyManagers, null, null) }
        return Tls(context, sha256(store.getCertificate(TLS).encoded))
    }

    private fun createTlsKey() {
        fun generate(strongBox: Boolean) {
            val spec = KeyGenParameterSpec.Builder(TLS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                .setCertificateSubject(X500Principal("CN=gotchidock"))
                .setIsStrongBoxBacked(strongBox)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(spec)
                generateKeyPair()
            }
        }
        try {
            generate(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false)
        } catch (_: ProviderException) {
            generate(strongBox = false)
        }
    }

    private fun secretKey(): SecretKey = store.getKey(SECRETS, null) as SecretKey? ?: KeyGenerator
        .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(SECRETS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }

    @Synchronized
    fun seal(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        return (cipher.iv + cipher.doFinal(text.toByteArray())).hex()
    }

    @Synchronized
    fun unseal(sealed: String): String? = try {
        val data = sealed.unhex()!!
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, data, 0, 12))
        String(cipher.doFinal(data, 12, data.size - 12))
    } catch (_: GeneralSecurityException) {
        null
    }
}
