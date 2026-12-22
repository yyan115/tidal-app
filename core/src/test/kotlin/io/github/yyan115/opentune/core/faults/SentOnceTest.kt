package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.FaultRow
import io.github.yyan115.opentune.core.FaultServer
import io.github.yyan115.opentune.core.Line
import io.github.yyan115.opentune.core.ListenSteps
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.Outcome
import io.github.yyan115.opentune.core.Sweep
import io.github.yyan115.opentune.core.TidalSteps
import io.github.yyan115.opentune.core.WatchedClient
import io.github.yyan115.opentune.core.Wire
import java.util.logging.Level
import java.util.logging.Logger
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Every request that changes something, such as a new playlist, a saved song, a sign-in or a
 * listen, arrives at its server once, whatever the connection does. Each is tried over HTTP/1.1 and
 * over HTTP/2, with a connection that was used before and without one, against a server that has
 * four addresses as TIDAL has. A repeat of OkHttp would go to each of them.
 */
class SentOnceTest {
    /** How an attempt goes wrong. [shape] is the answer of the server. */
    private enum class Trouble(
        val label: String,
        val fault: NetworkFault?,
        val shape: (MockResponse) -> MockResponse = { it }
    ) {
        BEFORE_THE_ANSWER(
            "cut before the answer",
            NetworkFault.CUT_BEFORE_ANSWER,
            { NetworkFaults.shape(NetworkFault.CUT_BEFORE_ANSWER, it) }
        ),
        IN_THE_ANSWER(
            "cut in the answer",
            NetworkFault.CUT_IN_BODY,
            { NetworkFaults.shape(NetworkFault.CUT_IN_BODY, it) }
        ),
        CLOSED("connection closed by the server while it waited", null),
        RETRY_NOW(
            "status 503 that asks for a repeat at once",
            NetworkFault.SERVER_ERROR,
            { MockResponse().setResponseCode(503).setHeader("Retry-After", "0") }
        ),
        TIMEOUT_OF_THE_SERVER(
            "status 408",
            NetworkFault.SERVER_ERROR,
            { MockResponse().setResponseCode(408) }
        )
    }

    private class Attempt(
        val row: FaultRow,
        val trouble: Trouble,
        val http2: Boolean,
        val used: Boolean
    ) {
        override fun toString() = "${row.name}, ${trouble.label}, " +
            (if (http2) "HTTP/2" else "HTTP/1.1") +
            (if (used) ", used connection" else ", new connection")
    }

    private val rows = TidalSteps.all + ListenSteps.all + ListenSteps.uploads
    private val logOfOkHttp = Logger.getLogger(OkHttpClient::class.java.name)
    private var level: Level? = null

    // OkHttp, which the test server uses too, writes every connection that a test cuts to the log.
    @Before fun quiet() {
        level = logOfOkHttp.level
        logOfOkHttp.level = Level.WARNING
    }

    @After fun loud() {
        logOfOkHttp.level = level
    }

    private fun attempts(rows: List<FaultRow>, troubles: List<Trouble>) = rows.flatMap { row ->
        troubles.flatMap { trouble ->
            listOf(false, true).flatMap { http2 ->
                val used = if (trouble == Trouble.CLOSED) listOf(true) else listOf(false, true)
                used.map { Attempt(row, trouble, http2, it) }
            }
        }
    }

    /** The attempts that went wrong. [wrong] gets the arrivals of the request and its end. */
    private fun problems(attempts: List<Attempt>, wrong: (Int, Outcome) -> String?): List<String> =
        Sweep().use { sweep ->
            sweep.run(
                attempts.map { attempt ->
                    "$attempt" to {
                        val line = Line(attempt.http2, ADDRESSES)
                        val trouble = attempt.trouble
                        val server = FaultServer(attempt.row, trouble.fault, line, trouble.shape)
                        sweep.serve(server) { wrongEnd(attempt, it, line, wrong) }
                    }
                }
            )
        }

    private fun wrongEnd(
        attempt: Attempt,
        server: FaultServer,
        line: Line,
        wrong: (Int, Outcome) -> String?
    ): String? {
        WatchedClient(attempt.row, line = line).use { client ->
            if (attempt.used) client.openConnection(server)
            if (attempt.trouble == Trouble.CLOSED) {
                server.hangUp()
                client.awaitClosedConnection()
            }
            val done = attempt.row.act(Wire(server, client.http, attempt.trouble.fault))
            // A read can be sent on a connection that closed, and then it never arrives.
            if (attempt.row.changes) server.awaitArrivals(client.sent)
            return wrong(server.aimed, done.outcome)
        }
    }

    // Fixes: Playlist or folder created more than once when the connection broke
    // Fixes the kind (table): Playlist or folder created more than once when the connection broke
    @Test fun aChangeArrivesOnceWhateverTheConnectionDoes() {
        val changes = rows.filter(FaultRow::changes)
        assertTrue("Only ${changes.size} requests that change something", changes.size >= 23)
        assertEquals(
            emptyList<String>(),
            problems(attempts(changes, Trouble.entries)) { arrivals, _ ->
                "arrived $arrivals times".takeIf { arrivals != 1 }
            }
        )
    }

    /**
     * A server closes a connection that waits for some time. The request that comes next goes over
     * another connection, and the listener notices nothing. A request that only reads may have
     * arrived on the connection that closed as well, and that does no harm.
     */
    @Test fun aRequestAfterAConnectionThatTheServerClosedGetsItsAnswer() {
        assertEquals(
            emptyList<String>(),
            problems(attempts(rows, listOf(Trouble.CLOSED))) { _, outcome ->
                (outcome as? Outcome.Failed)?.let { "ended with ${it.error}" }
            }
        )
    }

    /**
     * What only reads can be asked for again without harm, and a repeat often mends it. OkHttp
     * repeats it for sure when the connection was used before.
     */
    @Test fun aRequestThatOnlyReadsIsStillRepeated() {
        val reads = attempts(rows.filterNot(FaultRow::changes), listOf(Trouble.BEFORE_THE_ANSWER))
        assertEquals(
            emptyList<String>(),
            problems(reads.filter(Attempt::used)) { arrivals, _ ->
                "arrived $arrivals times".takeIf { arrivals < 2 }
            }
        )
    }

    private companion object {
        const val ADDRESSES = 4
    }
}
