package io.github.yyan115.opentune

import android.net.TrafficStats
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.rules.ExternalResource

/**
 * Puts a [FakeTidal] on the network of the emulator, at the addresses of TIDAL. An app that knows
 * no other address, such as the release app, then talks to the fake without a change.
 *
 * scripts/release_app_network.sh prepares the emulator: it trusts the authority that signed the
 * [certificate], sends every question for a name to [NAMES] and every connection to [NOWHERE], the
 * address that each name of TIDAL gets, to [SECURE]. That address belongs to no computer, so a
 * connection that is not turned around reaches nobody. No other name has an address.
 */
class TidalOnTheNetwork(
    private val tidal: FakeTidal,
    private val certificate: () -> ByteArray,
    private val key: () -> ByteArray
) : ExternalResource() {
    private val server = promptServer()
    private val client = OkHttpClient()
    private var names: DatagramSocket? = null

    /** The requests of the app to hosts of TIDAL that the fake has no answer for. */
    val unknown = CopyOnWriteArrayList<String>()

    /** The covers that were asked for. */
    val covers = AtomicInteger()

    /** A network without a way out: every connection ends without an answer. */
    @Volatile var away = false

    override fun before() {
        server.useHttps(sockets().socketFactory, false)
        server.dispatcher = Front()
        server.start(InetAddress.getByName("127.0.0.1"), SECURE)
        // Every socket of a device test says what it is for (see DeviceChecks).
        TrafficStats.setThreadStatsTag(NAMES)
        names = DatagramSocket(NAMES, InetAddress.getByName("127.0.0.1")).also { socket ->
            val _ = thread(name = "names") { answerNames(socket) }
        }
        TrafficStats.clearThreadStatsTag()
    }

    override fun after() {
        names?.close()
        server.shutdown()
    }

    private fun sockets(): SSLContext {
        val own = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certificate()))
        val secret = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key()))
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setKeyEntry("tidal", secret, CharArray(0), arrayOf(own))
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(keys, CharArray(0)) }
        return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
    }

    /** Hands each request to the fake, at the place where the device tests ask for the same. */
    private inner class Front : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            if (away) {
                return MockResponse()
                    .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START)
            }
            val asked = request.requestUrl!!
            val files = tidal.audioAddress
            val place = when (asked.host) {
                "api.tidal.com" -> files.toHttpUrl().resolve(asked.encodedPath).toString()
                "auth.tidal.com" -> files.toHttpUrl().resolve("/oauth/token").toString()
                "resources.tidal.com" -> (files + COVER).also { val _ = covers.incrementAndGet() }
                "audio.tidal.com" -> files + asked.encodedPath.removePrefix("/")
                else -> null
            }
            if (place == null) {
                unknown += "${request.method} ${asked.host}${asked.encodedPath}"
                return MockResponse().setResponseCode(404)
            }
            val there = place.toHttpUrl().newBuilder().encodedQuery(asked.encodedQuery).build()
            val body = request.body.readByteArray().toRequestBody()
                .takeIf { request.method !in setOf("GET", "HEAD") }
            client.newCall(
                Request.Builder().url(there).method(request.method!!, body).build()
            ).execute().use { answer ->
                if (answer.code == 404) unknown += "${request.method} ${asked.encodedPath}"
                val found = MockResponse().setResponseCode(answer.code)
                    .setBody(Buffer().write(answer.body.bytes()))
                answer.header("ETag")?.let { val _ = found.setHeader("ETag", it) }
                return found
            }
        }
    }

    private fun answerNames(socket: DatagramSocket) {
        val packet = DatagramPacket(ByteArray(1_500), 1_500)
        while (true) {
            try {
                socket.receive(packet)
            } catch (closed: SocketException) {
                check(socket.isClosed) { "The questions for names stopped: $closed" }
                return
            }
            val answer = answer(packet.data.copyOf(packet.length))
            socket.send(DatagramPacket(answer, answer.size, packet.socketAddress))
            packet.length = packet.data.size
        }
    }

    /** The answer to a question for a name in the form of RFC 1035. */
    private fun answer(question: ByteArray): ByteArray {
        val labels = mutableListOf<String>()
        var at = HEADER
        while (question[at].toInt() != 0) {
            val length = question[at].toInt()
            labels += String(question, at + 1, length, Charsets.US_ASCII)
            at += length + 1
        }
        val name = labels.joinToString(".").lowercase()
        val ofTidal = name == "tidal.com" || name.endsWith(".tidal.com")
        val address = ofTidal && question[at + 2].toInt() == TYPE_A
        val whole = question.copyOf(at + QUESTION_END)
        // An answer, to a question that wants one from another server, without a fault or with the
        // fault that the name does not exist.
        whole[2] = 0x81.toByte()
        whole[3] = (if (ofTidal) 0x80 else 0x83).toByte()
        whole[7] = if (address) 1 else 0
        // No other records, whatever the question brought along.
        for (place in 8 until HEADER) whole[place] = 0
        if (!address) return whole
        // The name of the question, the type A, the class of the internet, a minute, four bytes.
        val record = byteArrayOf(0xC0.toByte(), HEADER.toByte(), 0, 1, 0, 1, 0, 0, 0, 60, 0, 4)
        return whole + record + InetAddress.getByName(NOWHERE).address
    }

    companion object {
        /** The ports of the phone to which scripts/release_app_network.sh turns the app. */
        const val SECURE = 18_443
        const val NAMES = 18_053

        /** An address for examples in documents (RFC 5737), which no computer has. */
        const val NOWHERE = "192.0.2.1"

        /** The host of the files of a stream. */
        const val FILES = "https://audio.tidal.com/"
        const val COVER = "cover.jpg"
        private const val HEADER = 12
        private const val QUESTION_END = 5
        private const val TYPE_A = 1
    }
}
