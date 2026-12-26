package io.github.yyan115.opentune.core

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A change whose answer was lost is told apart from a change that was never sent. TIDAL may hold
 * the first, so the app looks at the library again, and it cannot hold the second. The table of
 * faults checks this for every change of the client. These cases show what the caller sees.
 */
class LostAnswerTest {
    /** What a change ended with, how often it was sent, and what the app was told of it. */
    private class Ended(
        val outcome: Outcome,
        val sent: Int,
        val written: List<LibraryList>,
        val unsure: Int
    ) {
        val error get() = (outcome as? Outcome.Failed)?.error
    }

    /** The change of the row [name] under [fault], with a limit for the whole call. */
    private fun change(
        name: String,
        fault: NetworkFault,
        limit: Long = TidalClient.CALL_TIMEOUT_MILLIS,
        shape: (MockResponse) -> MockResponse = { NetworkFaults.shape(fault, it) },
        call: suspend TidalClient.() -> Any?
    ): Ended {
        val row = TidalSteps.all.first { it.name == name }
        val written = CopyOnWriteArrayList<LibraryList>()
        val unsure = AtomicInteger()
        FaultServer(row, fault, shape = shape).use { server ->
            val watched = WatchedClient(row)
            val client = TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                MemorySession(TidalSteps.SESSION),
                watched.http,
                apiBase = server.url("/v1/"),
                callTimeoutMillis = limit
            )
            client.onLibraryWritten = { written += it }
            client.onChangeUnconfirmed = { unsure.incrementAndGet() }
            val outcome = NetworkFaults.attempt { runBlocking { client.call() } }
            return Ended(outcome, watched.sent, written, unsure.get())
        }
    }

    @Test fun aChangeThatTidalConfirmedIsMadeAlsoWhenTheAnswerBreaksOff() {
        val ended = change("POST v1 users/{}/favorites/albums", NetworkFault.CUT_IN_BODY) {
            setAlbumFavorite("9", true)
        }
        assertEquals(null, ended.error)
        assertEquals(listOf(LibraryList.Albums), ended.written)
        assertEquals(0, ended.unsure)
    }

    @Test fun aNewPlaylistWhoseAnswerBreaksOffIsALostAnswer() {
        val ended = change("POST v1 users/{}/playlists", NetworkFault.CUT_IN_BODY) {
            createPlaylist("Mine")
        }
        assertTrue("${ended.error}", AnswerLostException.isIn(ended.error!!))
        assertEquals(emptyList<LibraryList>(), ended.written)
        assertEquals(1, ended.unsure)
    }

    @Test fun aChangeThatRunsOutOfTimeIsALostAnswer() {
        // The limit grows until the machine is fast enough to send the change within it.
        val ended = generateSequence(250L) { it * 2 }.map { limit ->
            change("POST v1 users/{}/playlists", NetworkFault.NO_ANSWER, limit) {
                createPlaylist("Mine")
            }
        }.first { it.sent > 0 }
        assertTrue("${ended.error}", ended.error is IOException)
        assertTrue("${ended.error}", AnswerLostException.isIn(ended.error!!))
        assertEquals(1, ended.unsure)
    }

    /** A server in front of TIDAL answers with such a status when TIDAL is down or too slow. */
    @Test fun aStatusFromFiveHundredLeavesAChangeOpenAndALowerOneRefusesIt() {
        for (status in listOf(400, 404, 429, 499, 500, 503, 599)) {
            val answer = { _: MockResponse -> MockResponse().setResponseCode(status) }
            val ended = change(
                "POST v1 users/{}/playlists",
                NetworkFault.SERVER_ERROR,
                shape = answer
            ) { createPlaylist("Mine") }
            assertEquals("$status", status, (ended.error as? ServiceException)?.status)
            assertEquals("$status", if (status >= 500) 1 else 0, ended.unsure)
        }
    }

    @Test fun aChangeThatWasNeverSentIsNoLostAnswer() {
        val ended = change("POST v1 users/{}/playlists", NetworkFault.REFUSED) {
            createPlaylist("Mine")
        }
        assertTrue("${ended.error}", ended.error is IOException)
        assertFalse(AnswerLostException.isIn(ended.error!!))
        assertEquals(0, ended.sent)
        assertEquals(0, ended.unsure)
    }
}
