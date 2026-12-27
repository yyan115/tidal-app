package io.github.yyan115.opentune

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.rules.ExternalResource

/**
 * A server on the device for the stream of a music video. The app takes a video only over HTTPS,
 * so the server makes a certificate of its own, which the connections of the test process trust
 * until the test ends.
 */
class VideoServer : ExternalResource() {
    private val server = promptServer()
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val sockets = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val names = HttpsURLConnection.getDefaultHostnameVerifier()

    /** The number of the requests that arrived. */
    val requests get() = server.requestCount

    /** Serves [content] once, and gives its address. */
    fun serve(content: ByteArray): String {
        server.enqueue(MockResponse().setBody(Buffer().write(content)))
        return server.url("/video.wav").toString()
    }

    override fun before() {
        val digests = arrayOf(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(*digests).build()
            )
        }.generateKeyPair()
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry(NAME, keys.getCertificate(NAME))
        }
        val own = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(keys, null) }
        val known = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trusted) }
        val secure = SSLContext.getInstance("TLS")
            .apply { init(own.keyManagers, known.trustManagers, null) }
        server.useHttps(secure.socketFactory, false)
        server.start()
        HttpsURLConnection.setDefaultSSLSocketFactory(secure.socketFactory)
        // The certificate names no host.
        HttpsURLConnection.setDefaultHostnameVerifier { host, _ -> host == server.hostName }
    }

    override fun after() {
        HttpsURLConnection.setDefaultSSLSocketFactory(sockets)
        HttpsURLConnection.setDefaultHostnameVerifier(names)
        server.shutdown()
        keys.deleteEntry(NAME)
    }

    private companion object {
        const val NAME = "video-server"
    }
}
