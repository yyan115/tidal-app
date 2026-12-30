package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.RequestLog
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The debug log of a listener names each request that failed, with the time that it took. One that
 * the app gave up, such as for a screen that was left, is no failure.
 */
class RequestLogTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = promptServer()
    private val log by lazy { DebugLog(folder.root.resolve("debug/events.log")) }
    private val client by lazy {
        OkHttpClient.Builder().addInterceptor(RequestLog({ log }) { true })
            .readTimeout(READ_MS, TimeUnit.MILLISECONDS).build()
    }

    @Before fun start() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.start()
    }

    @After fun stop() {
        server.shutdown()
    }

    /** Sends a request that gets no answer and [may] take this long in all, and gives the log. */
    private fun failed(may: Long, gaveUp: Boolean): String {
        // The wait for an answer ends the call only when nothing else is to end it.
        val wait = if (gaveUp || may == SHORT_MS) LONG_MS else READ_MS
        val call = client.newBuilder().readTimeout(wait, TimeUnit.MILLISECONDS).build()
            .newCall(Request.Builder().url(server.url("/v1/tracks/1")).build())
        call.timeout().timeout(may, TimeUnit.MILLISECONDS)
        if (gaveUp) {
            val _ = thread {
                server.takeRequest()
                call.cancel()
            }
        }
        assertThrows(IOException::class.java) { call.execute().close() }
        return log.entries().joinToString { it.text }
    }

    private fun lines(text: String) = Regex("failed after").findAll(text).count()

    // Fixes: Request that ran out of its time missing in the debug log
    @Test fun aRequestThatRanOutOfItsTimeIsNamed() {
        assertEquals(1, lines(failed(may = SHORT_MS, gaveUp = false)))
    }

    // Fixes the kind (table): Request that ran out of its time missing in the debug log
    @Test fun everyWayToFailIsNamedAndARequestThatWasGivenUpIsNot() {
        // The time that the call may take, whether the app gives it up, and the lines it leaves.
        val ways = listOf(
            Triple(SHORT_MS, false, 1),
            Triple(LONG_MS, false, 1),
            Triple(0L, false, 1),
            Triple(LONG_MS, true, 0),
            Triple(0L, true, 0)
        )
        for ((may, gaveUp, wanted) in ways) {
            val before = lines(log.entries().joinToString { it.text })
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val added = lines(failed(may, gaveUp)) - before
            assertEquals("The call may take $may ms, given up: $gaveUp", wanted, added)
        }
    }

    private companion object {
        const val READ_MS = 200L
        const val LONG_MS = 30_000L

        /** Long enough for a slow machine to begin the request within a tenth of it. */
        const val SHORT_MS = 3_000L
    }
}
