package io.github.yyan115.opentune

import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Provider
import java.security.Security
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.ManagerFactoryParameters
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.TrustManagerFactorySpi

/**
 * A certificate for [hosts] that a test server shows in the place of the real one. It is made when
 * the tests start, with a key that never leaves the process, so no key is kept in the repository.
 */
class TestCertificate(private val hosts: Collection<String>) {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }
        .generateKeyPair()
    val certificate: X509Certificate = sign()

    /** Makes the server side of a connection with this certificate. */
    fun serverSockets(): SSLSocketFactory {
        // The store is in memory only, and it asks for some password.
        val password = "test".toCharArray()
        val store = emptyStore()
        store.setKeyEntry("server", keys.private, password, arrayOf(certificate))
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        managers.init(store, password)
        return SSLContext.getInstance("TLS")
            .apply { init(managers.keyManagers, null, null) }.socketFactory
    }

    /** The form of a certificate is in RFC 5280, and the way to write it down in X.690 (DER). */
    private fun sign(): X509Certificate {
        val algorithm = der(SEQUENCE, der(OBJECT_ID, ECDSA_WITH_SHA256))
        val name = der(SEQUENCE, der(SET, der(SEQUENCE, der(OBJECT_ID, COMMON_NAME), NAME)))
        val alternatives = hosts.map { der(DNS_NAME, it.toByteArray()) }.toTypedArray()
        val content = der(
            SEQUENCE,
            der(VERSION, der(INTEGER, byteArrayOf(2))),
            der(INTEGER, byteArrayOf(1)),
            algorithm,
            name,
            der(SEQUENCE, der(TIME, "200101000000Z"), der(TIME, "491231235959Z")),
            name,
            keys.public.encoded,
            der(
                EXTENSIONS,
                der(
                    SEQUENCE,
                    der(
                        SEQUENCE,
                        der(OBJECT_ID, ALTERNATIVE_NAMES),
                        der(OCTETS, der(SEQUENCE, *alternatives))
                    )
                )
            )
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(content)
            sign()
        }
        val signed = der(SEQUENCE, content, algorithm, der(BITS, byteArrayOf(0), signature))
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(signed)) as X509Certificate
    }

    private companion object {
        const val INTEGER = 0x02
        const val BITS = 0x03
        const val OCTETS = 0x04
        const val OBJECT_ID = 0x06
        const val TEXT = 0x0C
        const val TIME = 0x17
        const val SEQUENCE = 0x30
        const val SET = 0x31
        const val DNS_NAME = 0x82
        const val VERSION = 0xA0
        const val EXTENSIONS = 0xA3
        val ECDSA_WITH_SHA256 = byteArrayOf(42, -122, 72, -50, 61, 4, 3, 2)
        val COMMON_NAME = byteArrayOf(85, 4, 3)
        val ALTERNATIVE_NAMES = byteArrayOf(85, 29, 17)
        val NAME = der(TEXT, "OpenTune tests")

        fun der(tag: Int, text: String) = der(tag, text.toByteArray())

        /** One value: its kind, the number of its bytes and the bytes. */
        fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val size = parts.sumOf { it.size }
            val length = when {
                size < 0x80 -> byteArrayOf(size.toByte())
                size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
                else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
            }
            return parts.fold(byteArrayOf(tag.toByte()) + length) { all, part -> all + part }
        }
    }
}

private fun emptyStore() = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }

/**
 * Lets every client of the process trust [certificate] and no other one, or beside it the ones of
 * the system while [andTheSystem] is true. A client that brings no trust of its own, such as OkHttp
 * and HttpURLConnection, asks the security providers of Java for it, and this one is the first. So
 * the app keeps its clients as they are, and only the process of the tests trusts the certificate.
 * It has to be in place before the app creates its clients.
 */
class TestTrust(
    private val certificate: () -> X509Certificate,
    private val andTheSystem: () -> Boolean = { false }
) {
    private val platform = TrustManagerFactory.getInstance(ALGORITHM).provider

    // The constructor that takes the version as a text came with Android 14.
    @Suppress("DEPRECATION")
    private val provider = object : Provider(NAME, 1.0, "The certificate of the tests") {
        init {
            putService(object : Service(this, KIND, ALGORITHM, NAME, null, null) {
                override fun newInstance(constructorParameter: Any?) = Trust()
            })
        }
    }

    fun install() {
        Security.insertProviderAt(provider, 1)
    }

    fun remove() = Security.removeProvider(NAME)

    private fun trusted(): KeyStore = emptyStore().apply {
        setCertificateEntry("tests", certificate())
        if (andTheSystem()) {
            val system = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            system.aliases().asSequence().forEach {
                setCertificateEntry(it, system.getCertificate(it))
            }
        }
    }

    /** The trust of the platform, with the certificates of [trusted] where it has none to go by. */
    private inner class Trust : TrustManagerFactorySpi() {
        private val factory = TrustManagerFactory.getInstance(ALGORITHM, platform)

        override fun engineInit(store: KeyStore?) = factory.init(store ?: trusted())

        override fun engineInit(parameters: ManagerFactoryParameters?) = factory.init(parameters)

        override fun engineGetTrustManagers(): Array<TrustManager> = factory.trustManagers
    }

    private companion object {
        const val NAME = "OpenTuneTests"
        const val KIND = "TrustManagerFactory"
        val ALGORITHM: String = TrustManagerFactory.getDefaultAlgorithm()
    }
}
