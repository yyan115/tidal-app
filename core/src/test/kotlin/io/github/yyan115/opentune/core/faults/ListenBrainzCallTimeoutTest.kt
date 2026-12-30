package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.AppHttp
import io.github.yyan115.opentune.core.Listen
import io.github.yyan115.opentune.core.ListenBrainzClient
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.Outcome
import io.github.yyan115.opentune.core.promptServer
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * A call to the scrobbling server ends in a time of its own, as a call to TIDAL does. The check of
 * a token reads its answer, and an answer that arrives a sign at a time keeps every read within the
 * timeout of the client. The answer to a submission is short, so its slow answer is one that does
 * not come. It would hold the listens for the 45 seconds of the read timeout.
 */
class ListenBrainzCallTimeoutTest {
    private val server = promptServer()
    private val pool = Executors.newCachedThreadPool()
    private val http = AppHttp.builder().build()
    private val listen = Listen(1_700_000_000, "Artist", "Title", "Album", 200_000, 3)
    private val calls = mapOf<String, (ListenBrainzClient) -> Any?>(
        "the check of a token" to { it.validate() },
        "a listen" to { it.submit(listOf(it.listenJson(listen))) },
        "playing now" to { it.playingNow("Artist", "Title", "Album", 1_000) }
    )

    @Before fun setUp() {
        server.start()
    }

    @After fun tearDown() {
        pool.shutdownNow()
        server.shutdown()
    }

    /** The answer to the check arrives [signs] at a time, every 100 ms, with [padding] blanks. */
    private fun serve(signs: Long, padding: Int, submission: MockResponse) {
        val body = """{"valid":true,"user_name":"someone"}""" + " ".repeat(padding)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path == "/1/validate-token") {
                    MockResponse().setBody(body).throttleBody(signs, 100, TimeUnit.MILLISECONDS)
                } else {
                    submission
                }
        }
    }

    /** What each of the calls ends with, when it may take [limit] in all. They run side by side. */
    private fun ends(limit: Long): Map<String, Outcome> {
        val client = ListenBrainzClient(
            http,
            { server.url("/").toString() },
            { "token" },
            callTimeoutMillis = limit
        )
        return calls.mapValues { (_, call) ->
            pool.submit(Callable { NetworkFaults.attempt { call(client) } })
        }.mapValues { (_, running) ->
            try {
                running.get(MOST_SECONDS, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                Outcome.Failed(TimeoutException("The call did not end in $MOST_SECONDS s"))
            }
        }
    }

    // Fixes: Endless wait for a very slow answer of the scrobbling server
    // Fixes the kind (table): Endless wait for a very slow answer of the scrobbling server
    @Test fun aSlowServerEndsEveryKindOfCallWithALostConnection() {
        serve(1, 400, MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val others = ends(500).filterValues { (it as? Outcome.Failed)?.error !is IOException }
        assertEquals("Calls that did not end as a lost connection", emptySet<String>(), others.keys)
    }

    @Test fun aSlowAnswerThatEndsWithinTheLimitIsNotCut() {
        serve(
            8,
            0,
            MockResponse().setBody(
                """{"status":"ok"}"""
            ).setHeadersDelay(300, TimeUnit.MILLISECONDS)
        )
        val failed = ends(20_000).filterValues { it is Outcome.Failed }
        assertEquals("Calls that failed", emptySet<String>(), failed.keys)
    }

    private companion object {
        const val MOST_SECONDS = 30L
    }
}
