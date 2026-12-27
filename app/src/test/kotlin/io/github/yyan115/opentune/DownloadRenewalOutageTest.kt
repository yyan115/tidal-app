package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.data.DownloadRetry
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A download asks TIDAL for the stream of its song, and that needs a renewal of the session when
 * the session ran out. While TIDAL is down or busy, or the connection breaks, the renewal fails,
 * and the download waits and tries again. A session that is gone needs the listener, and no try
 * before the sign-in helps.
 */
@UnstableApi
class DownloadRenewalOutageTest {
    private class Held(var value: Session?) : SessionStore {
        override fun read() = value
        override fun write(session: Session) {
            value = session
        }
        override fun clear() {
            value = null
        }
    }

    private val ran = Session("old", "refresh-old", System.currentTimeMillis() - 1_000, "123", "IN")
    private val page = "<html><body>Log in to use this network.</body></html>"

    /** What the request for the stream of a song ends with, when the token address answers so. */
    private fun asked(token: MockResponse): Throwable = promptServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if (request.path == "/oauth/token") {
                token
            } else {
                MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val client = TidalClient(
            { ClientIdentity("test-client", "test-secret") },
            Held(ran),
            apiBase = server.url("/v1/").toString(),
            authBase = server.url("/oauth/").toString(),
            apiBaseV2 = server.url("/v2/").toString()
        )
        assertThrows(Exception::class.java) {
            runBlocking { val _ = client.stream("42", AudioQuality.LOSSLESS) }
        }
    }

    // Fixes: Message to sign in again and failed downloads during a short outage of TIDAL
    @Test fun aDownloadThatNeedsARenewalWhileTidalIsDownOrBusyWaitsAndTriesAgain() {
        val outage = mapOf(
            "problem:HTTP_SERVER:500" to MockResponse().setResponseCode(500).setBody("{}"),
            "problem:HTTP_SERVER:503" to MockResponse().setResponseCode(503).setBody(page),
            "problem:HTTP_RATE_LIMIT:429" to MockResponse().setResponseCode(429)
                .setHeader("Retry-After", "30").setBody("{}"),
            "problem:UNREADABLE_RESPONSE:502" to MockResponse().setBody(page)
                .setHeader("Content-Type", "text/html")
        )
        for ((code, answer) in outage) {
            val error = asked(answer)
            assertTrue("$code: $error", DownloadRetry.passes(error))
            assertEquals(code, downloadErrorCode(error))
        }
    }

    @Test fun aDownloadThatNeedsARenewalWhileTheConnectionBreaksWaitsAndTriesAgain() {
        val error = asked(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertTrue("$error", error is IOException)
        assertTrue(DownloadRetry.passes(error))
        assertEquals("interrupted", downloadErrorCode(error))
    }

    @Test fun aSessionThatIsGoneNeedsASignInAndIsNoFaultOfTheSong() {
        val refusals = mapOf(
            "invalid_grant" to "problem:SESSION_EXPIRED:401",
            "invalid_client" to "problem:SIGN_IN_CONFIG_REJECTED:401"
        )
        for ((answer, code) in refusals) {
            val gone = MockResponse().setResponseCode(400).setBody("""{"error":"$answer"}""")
            val error = asked(gone)
            assertTrue("$error", error is ServiceException)
            assertTrue(answer, DownloadRetry.needsSignIn(error))
            assertFalse(answer, DownloadRetry.passes(error))
            assertFalse(answer, DownloadRetry.refused(error))
            assertEquals(code, downloadErrorCode(error))
        }
    }
}
