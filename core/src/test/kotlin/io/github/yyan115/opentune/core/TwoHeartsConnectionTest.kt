package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A saved song is sent on the open connection, so a tap on a heart waits for no new one. */
class TwoHeartsConnectionTest {
    private val server = promptServer()

    private val store = object : SessionStore {
        override fun read() = Session("a", "r", System.currentTimeMillis() + 3_600_000, "1", "US")

        override fun write(session: Session) = Unit

        override fun clear() = Unit
    }

    private val client by lazy {
        TidalClient(
            { ClientIdentity("test-client", "test-secret") },
            store,
            apiBase = server.url("/v1/").toString()
        )
    }

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    @Test fun theConnectionOfASavedSongIsKeptForFiveSeconds() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        client.setFavorite("7", true)
        val answered = System.nanoTime()
        assertEquals(1, client.heartConnections.connectionCount())
        while (client.heartConnections.connectionCount() > 0) {
            assertTrue("It stays open", System.nanoTime() - answered < 2 * KEPT_NANOS)
            Thread.sleep(50)
        }
        assertTrue("It closes too early", System.nanoTime() - answered >= KEPT_NANOS * 9 / 10)
    }

    @Test fun twoHeartsInARowUseTheOpenConnection() = runBlocking {
        repeat(2) { server.enqueue(MockResponse().setBody("{}")) }
        client.setFavorite("7", true)
        client.setFavorite("7", false)
        // The number of a request on its connection.
        assertEquals(listOf(0, 1), List(2) { server.takeRequest().sequenceNumber })
    }

    private companion object {
        const val KEPT_NANOS = 5_000_000_000L
    }
}
