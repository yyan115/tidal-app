package io.github.yyan115.opentune

import io.github.yyan115.opentune.StandInServers.Answer
import java.net.ConnectException
import java.net.ProxySelector
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The servers of a test answer under the names of the real ones, and no name is looked up. */
class StandInServersTest {
    private val before: ProxySelector? = ProxySelector.getDefault()
    private val seen = SeenServers()
    private val large = ByteArray(200_000) { it.toByte() }
    private val standIns = StandInServers(
        mapOf(
            "api.example.com" to { path -> Answer("text/plain", "usual $path".toByteArray()) },
            "pictures.example.com" to { Answer("image/png", large) }
        )
    )
    private val trust = TestTrust({ standIns.certificate.certificate })

    @Before fun standIn() {
        trust.install()
        ProxySelector.setDefault(ConnectionRecorder(before, seen, standIns))
    }

    @After fun putBack() {
        ProxySelector.setDefault(before)
        trust.remove()
    }

    /** A client as the app makes one. A name that it looks up fails the test. */
    private fun client() = OkHttpClient.Builder().dns { throw UnknownHostException(it) }.build()

    private fun OkHttpClient.get(url: String): ByteArray =
        newCall(Request.Builder().url(url).build()).execute().use { it.body.bytes() }

    @Test fun eachServerAnswersUnderItsNameAndTheRequestsAreKept() {
        val client = client()
        repeat(2) {
            val text = client.get("https://api.example.com/a?b=$it").decodeToString()
            assertEquals("usual /a?b=$it", text)
        }
        assertArrayEquals(large, client.get("https://pictures.example.com/c.png"))
        assertEquals(
            listOf("api.example.com/a?b=0", "api.example.com/a?b=1", "pictures.example.com/c.png"),
            standIns.requests.toList()
        )
        assertEquals("One connection for each server", 2, client.connectionPool.connectionCount())
        assertEquals("No real server", 0, seen.take().size)
    }

    @Test fun aTestGivesItsOwnAnswersAndTheNextOneHasTheUsualOnes() {
        standIns.answers = { host, path ->
            Answer("text/plain", "mine".toByteArray(), 503)
                .takeIf { host == "api.example.com" && path == "/mine" }
        }
        val client = client()
        val request = Request.Builder().url("https://api.example.com/mine").build()
        client.newCall(request).execute().use {
            assertEquals(503, it.code)
            assertEquals("mine", it.body.string())
        }
        val other = client.get("https://api.example.com/other").decodeToString()
        assertEquals("usual /other", other)
        standIns.startAgain()
        assertEquals(0, standIns.requests.size)
        val again = client.get("https://api.example.com/mine").decodeToString()
        assertEquals("usual /mine", again)
    }

    @Test fun aRequestThatSendsSomethingIsRefused() {
        val request = Request.Builder().url("https://api.example.com/a").post("".toRequestBody())
        client().newCall(request.build()).execute().use { assertEquals(405, it.code) }
    }

    @Test fun anotherServerIsRefusedOnTheDevice() {
        assertThrows(ConnectException::class.java) {
            val _ = client().get("https://api.tidal.com/v1/x")
        }
        assertEquals(listOf("api.tidal.com"), seen.take().map { it.host })
    }

    /** Neither is a failure of the network, after which a client tries another way. */
    @Test fun theRefusalOfAnotherServerIsAnAnswerAndNoBrokenConnection() {
        val client = client().newBuilder().proxy(standIns.refusal).build()
        client.newCall(Request.Builder().url("http://other.example.com/").build()).execute().use {
            assertEquals(403, it.code)
        }
        val failure = assertThrows(SSLPeerUnverifiedException::class.java) {
            val _ = client.get("https://other.example.com/")
        }
        assertTrue(failure.message, "other.example.com not verified" in failure.message.orEmpty())
        assertEquals("No request arrives", 0, standIns.requests.size)
    }

    @Test fun theCertificateNamesItsServersAndNoOtherOneIsTrusted() {
        assertEquals(
            setOf("api.example.com", "pictures.example.com"),
            standIns.certificate.certificate.subjectAlternativeNames.map { it[1] }.toSet()
        )
        // These make a certificate of their own, which the client does not know.
        val others = StandInServers(
            mapOf("other.example.com" to { Answer("text/plain", ByteArray(0)) })
        )
        ProxySelector.setDefault(ConnectionRecorder(before, seen, others))
        assertThrows(SSLException::class.java) {
            val _ = client().get("https://other.example.com/")
        }
    }
}
