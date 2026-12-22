package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.MemorySession
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.Outcome
import io.github.yyan115.opentune.core.RangedDownload
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.TidalSteps
import io.github.yyan115.opentune.core.promptServer
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A body that arrives one sign at a time keeps every read within the timeout of the client, so
 * that no read times out, and the call has no end. A call to TIDAL ends in a time of its own, and
 * that time does not reach the other users of the same client: the download of a song file and
 * the stream of the player take as long as the connection needs.
 */
class TidalClientCallTimeoutTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = promptServer()
    private val pool = Executors.newCachedThreadPool()
    private val expired =
        Session("old", "refresh-old", System.currentTimeMillis() - 1_000, "1", "IN")
    private val track =
        """{"id":42,"title":"Song","duration":200,"artist":{"id":7,"name":"Artist"},"album":{"id":9,"title":"Album"}}"""
    private val token =
        """{"access_token":"fresh-access","refresh_token":"fresh-refresh","expires_in":3600}"""
    private val account = """{"userId":456,"countryCode":"IN"}"""
    private val slowReads = NetworkFaults.client(NetworkFault.SLOW_BODY)

    /** A call of the client, the path of its request that gets the slow answer, and the session. */
    private class Case(
        val name: String,
        val slow: String,
        val session: Session?,
        val act: suspend TidalClient.() -> Unit
    )

    private suspend fun TidalClient.signIn() {
        val login = beginPkce()
        completePkce(login, "${TidalClient.PKCE_REDIRECT}?code=one-time-code&state=${login.state}")
    }

    private val cases = listOf(
        Case("a request", "/v1/tracks", TidalSteps.SESSION) { track("42") },
        Case("a renewal", "/oauth/token", expired) { track("42") },
        Case("the exchange of a code", "/oauth/token", null) { signIn() },
        Case("the account request", "/v1/sessions", null) { signIn() }
    )

    @Before fun setUp() {
        server.start()
    }

    @After fun tearDown() {
        pool.shutdownNow()
        server.shutdown()
    }

    /**
     * The answers of the server. The answer to a path that holds [slow] arrives [bytes] signs in
     * 100 ms, and it is followed by [padding] blanks that the reader of the answer does not need.
     */
    private fun serve(slow: String, bytes: Long, padding: Int) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val answer = when {
                    path.startsWith("/oauth/token") -> token
                    path.startsWith("/v1/sessions") -> account
                    else -> track
                }
                return if (slow in path) {
                    MockResponse().setBody(answer + " ".repeat(padding))
                        .throttleBody(bytes, 100, TimeUnit.MILLISECONDS)
                } else {
                    MockResponse().setBody(answer)
                }
            }
        }
    }

    private fun client(http: OkHttpClient, session: Session?, limit: Long) = TidalClient(
        { ClientIdentity("id", "secret") },
        MemorySession(session),
        http,
        apiBase = server.url("/v1/").toString(),
        authBase = server.url("/oauth/").toString(),
        callTimeoutMillis = limit
    )

    private fun Outcome.text() = when (this) {
        is Outcome.Returned -> "the result $value"
        is Outcome.Failed -> "${error.javaClass.simpleName}: ${error.message}"
    }

    /** What the call ends with, and the time that it took. */
    private fun ended(case: Case, limit: Long, bytes: Long, padding: Int): Pair<Outcome, Long> {
        serve(case.slow, bytes, padding)
        val tidal = client(slowReads, case.session, limit)
        val started = System.nanoTime()
        val call = pool.submit(
            Callable { NetworkFaults.attempt { runBlocking { case.act(tidal) } } }
        )
        val outcome = try {
            call.get(MOST_SECONDS, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            Outcome.Failed(
                TimeoutException("The call of ${case.name} did not end in $MOST_SECONDS s")
            )
        }
        return outcome to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    }

    // Fixes: Endless wait for a very slow answer of TIDAL
    // Fixes the kind (table): Endless wait for a very slow answer of TIDAL
    @Test fun anAnswerThatNeverStopsArrivingEndsEveryKindOfCallWithALostConnection() {
        val complaints = cases.mapNotNull { case ->
            val (outcome, took) = ended(case, 500, 1, 400)
            when {
                outcome is Outcome.Failed && outcome.error is TimeoutException ->
                    "${case.name}: ${outcome.error.message}"

                outcome !is Outcome.Failed || outcome.error !is IOException ->
                    "${case.name}: the call ended with ${outcome.text()}"

                took > 3_000 -> "${case.name}: the call took $took ms"

                else -> null
            }
        }
        assertEquals(emptyList<String>(), complaints)
    }

    @Test fun aSlowAnswerThatEndsWithinTheLimitIsNotCut() {
        val complaints = cases.mapNotNull { case ->
            val (outcome, _) = ended(case, 5_000, 20, 0)
            if (outcome is Outcome.Returned) null else "${case.name}: ${outcome.text()}"
        }
        assertEquals(emptyList<String>(), complaints)
    }

    @Test fun theLimitOfTheClientOfTidalDoesNotReachTheOtherUsersOfTheSameHttpClient() {
        val shared = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        val song = Random(9).nextBytes(6_000)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if ("/v1/" in
                request.path.orEmpty()
            ) {
                MockResponse().setBody(track)
            } else {
                MockResponse().setBody(Buffer().write(song))
                    .throttleBody(1_000, 400, TimeUnit.MILLISECONDS)
            }
        }
        runBlocking { client(shared, TidalSteps.SESSION, 500).track("42") }
        val part = File(folder.root, "song.part")
        val started = System.nanoTime()
        RangedDownload(shared).fetch(
            server.url("/song.flac").toString(),
            part,
            "quality",
            null,
            {},
            {},
            { false }
        ) { _, _ -> }
        val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue("The download took $took ms, which is not longer than the limit", took > 500)
        assertArrayEquals(song, part.readBytes())
    }

    private companion object {
        const val MOST_SECONDS = 5L
    }
}
