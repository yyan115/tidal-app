package io.github.yyan115.opentune.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** A read whose caller gives up ends with it, and does not wait for the answer. */
class AbandonedReadTest {
    private val server = promptServer()
    private lateinit var client: TidalClient

    @Before fun setUp() {
        server.start()
        client = TidalClient(
            { ClientIdentity("test-client", "test-secret") },
            object : SessionStore {
                override fun read() = Session("access", "refresh", Long.MAX_VALUE / 2, "123", "IN")
                override fun write(session: Session) = Unit
                override fun clear() = Unit
            },
            apiBase = server.url("/v1/").toString(),
            authBase = server.url("/oauth/").toString(),
            apiBaseV2 = server.url("/v2/").toString()
        )
    }

    @After fun tearDown() = server.shutdown()

    // Fixes the kind (table): Search waiting for the answer to the search before it
    @Test fun everyReadEndsWhenItsCallerGivesUp() = runBlocking {
        val reads = mapOf<String, suspend () -> Any>(
            "search" to { client.search("que") },
            "saved songs" to { client.allFavorites() },
            "followed artists" to { client.followedArtists() },
            "folders" to { client.playlistFolder() }
        )
        val waited = reads.filterValues { read ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val asked = server.requestCount
            val caller = launch(Dispatchers.Default) { val _ = read() }
            while (server.requestCount == asked) Thread.sleep(5)
            withTimeoutOrNull(5_000) { caller.cancelAndJoin() } == null
        }.keys
        assertEquals(emptySet<String>(), waited)
    }
}
