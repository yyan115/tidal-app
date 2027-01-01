package io.github.yyan115.opentune.core

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * One listener signs out while requests are on their way, and another one signs in. A request
 * belongs to the account that it was made for: it is never sent with the session of the next one,
 * and it ends with the sign-out.
 */
class AccountChangeTest {
    private lateinit var server: MockWebServer
    private lateinit var client: TidalClient
    private val store = object : SessionStore {
        @Volatile var value: Session? = null
        override fun read() = value
        override fun write(session: Session) {
            value = session
        }
        override fun clear() {
            value = null
        }
    }

    /** The requests of the interface, each as its path with the token that it carried. */
    private val sent = CopyOnWriteArrayList<String>()

    /** The requests whose path holds this text wait until the test lets them go. */
    @Volatile private var held = ""

    /** Whether TIDAL says that the grant of a renewal is gone. */
    @Volatile private var refused = false
    private var arrived = CountDownLatch(1)
    private var release = CountDownLatch(1)

    private fun session(token: String, user: String, expired: Boolean = false) = Session(
        token,
        "refresh-of-$user",
        if (expired) 0 else System.currentTimeMillis() + 3_600_000,
        user,
        "US"
    )

    @Before fun setUp() {
        server = promptServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                if (path.startsWith("/oauth/")) {
                    val asked = request.body.readUtf8()
                    hold("$path $asked")
                    if (refused && "grant_type=refresh_token" in asked) {
                        return MockResponse().setResponseCode(400)
                            .setBody("""{"error":"invalid_grant"}""")
                    }
                    return MockResponse().setBody(
                        """{"access_token":"renewed","refresh_token":"r","expires_in":3600}"""
                    )
                }
                sent += path + " with " + request.getHeader("Authorization").orEmpty()
                hold(path)
                if (path.endsWith("/sessions")) {
                    return MockResponse().setBody("""{"userId":2,"countryCode":"US"}""")
                }
                return MockResponse().setBody(
                    """{"data":{"id":"f1"},"name":"n","itemType":"FOLDER","items":[]}"""
                )
            }
        }
        server.start()
        client = TidalClient(
            { ClientIdentity("test-client", "test-secret") },
            store,
            apiBase = server.url("/v1/").toString(),
            authBase = server.url("/oauth/").toString(),
            apiBaseV2 = server.url("/v2/").toString()
        )
    }

    private fun hold(path: String) {
        if (held.isEmpty() || held !in path) return
        arrived.countDown()
        release.await(20, TimeUnit.SECONDS)
    }

    @After fun tearDown() {
        release.countDown()
        server.shutdown()
    }

    /** How a request came to its end: "ended" stands for the end by a sign-out. */
    private suspend fun Deferred<Result<*>>.end(): String {
        val result = withTimeoutOrNull(10_000) { await() } ?: return "still waiting"
        return when (val error = result.exceptionOrNull()) {
            null -> "answered"
            is CancellationException -> "ended"
            else -> error.javaClass.simpleName
        }
    }

    // Fixes: Action sent to the wrong TIDAL account after a quick sign-out and in
    @Test fun aRequestThatWaitedForTheTokenIsNotSentWithTheNextAccount() = runBlocking {
        store.value = session("token-of-first", "1", expired = true)
        held = "/oauth/"
        // The first request renews the token of the account, and the second one waits for that.
        val renewing = async(Dispatchers.IO) { runCatching { client.search("song") } }
        assertTrue("The token is asked for", arrived.await(10, TimeUnit.SECONDS))
        val folder = async(Dispatchers.Unconfined) {
            runCatching { client.createFolder("Secret of the first") }
        }
        client.signOut()
        store.value = session("token-of-second", "2")
        release.countDown()
        assertEquals("ended", folder.end())
        assertEquals("ended", renewing.end())
        assertEquals("Nothing of the first account was sent", emptyList<String>(), sent.toList())
    }

    @Test fun aRefusedRenewalDoesNotEndTheSessionOfASignInThatCameInBetween() = runBlocking {
        // The same listener signs in again while TIDAL refuses the session from before.
        store.value = session("token-from-before", "2", expired = true)
        refused = true
        held = "grant_type=refresh_token"
        val search = async(Dispatchers.IO) { runCatching { client.search("song") } }
        assertTrue("The token is asked for", arrived.await(10, TimeUnit.SECONDS))
        val login = client.beginPkce()
        client.completePkce(login, "tidal://login/auth?code=c&state=${login.state}")
        release.countDown()
        assertEquals("answered", search.end())
        assertEquals(false, client.sessionExpired.value)
        assertEquals("/v1/search with Bearer renewed", sent.last())
    }

    // Fixes: Action sent to the wrong TIDAL account when another one signs in without a sign-out
    // Fixes the kind (table): Action sent to the wrong TIDAL account when another one signs in without a sign-out
    @Test fun noRequestGoesOnWithAnAccountThatSignedInWithoutASignOut() = runBlocking {
        val sessions = mapOf(
            "the session of the first is there" to { },
            "the session of the first was lost" to { store.value = null }
        )
        for ((case, change) in sessions) {
            arrived = CountDownLatch(1)
            release = CountDownLatch(1)
            sent.clear()
            store.value = session("token-of-first", "1", expired = true)
            held = "grant_type=refresh_token"
            val renewing = async(Dispatchers.IO) { runCatching { client.search("song") } }
            assertTrue("The token is asked for", arrived.await(10, TimeUnit.SECONDS))
            val folder = async(Dispatchers.Unconfined) {
                runCatching { client.createFolder("Secret of the first") }
            }
            change()
            val login = client.beginPkce()
            client.completePkce(login, "tidal://login/auth?code=c&state=${login.state}")
            release.countDown()
            assertEquals(case, listOf("ended", "ended"), listOf(folder.end(), renewing.end()))
            assertEquals(case, "2", store.value?.userId)
            assertEquals(case, listOf("/v1/sessions with Bearer renewed"), sent.toList())
        }
    }

    // Fixes the kind (table): Action sent to the wrong TIDAL account after a quick sign-out and in
    @Test fun aSignOutEndsEveryRequestThatWaitsForItsAnswer() = runBlocking {
        val release = Release("77", "Album", "", type = ReleaseType.ALBUM)
        val playlist = Release("p1", "List", "", type = ReleaseType.PLAYLIST)
        val requests: Map<String, suspend () -> Any?> = linkedMapOf(
            "search" to { client.search("song") },
            "a page" to { client.pageJson("pages/home") },
            "the saved tracks" to { client.allFavorites() },
            "the folders" to { client.playlistFolder() },
            "the songs of an album" to { client.allTracks(release) },
            "a heart" to { client.setFavorite("5", true) },
            "a saved album" to { client.setAlbumFavorite("77", false) },
            "a follow" to { client.setArtistFollowed("31", true) },
            "a new playlist" to { client.createPlaylist("Mine") },
            "a song for a playlist" to { client.addToPlaylist("p1", "5") },
            "the songs of a playlist" to { client.allTracks(playlist) },
            "a new folder" to { client.createFolder("Mine") },
            "the stream of a song" to { client.stream("5", AudioQuality.LOSSLESS) },
            "the lyrics" to { client.lyrics("5") }
        )
        held = "/"
        store.value = session("token-of-first", "1")
        val running = requests.mapValues { (_, request) ->
            async(Dispatchers.IO) { runCatching { request() } }
        }
        withTimeout(10_000) { while (sent.size < requests.size) delay(5) }
        client.signOut()
        store.value = session("token-of-second", "2")
        assertEquals(requests.mapValues { "ended" }, running.mapValues { it.value.end() })
        assertEquals("No request carries the next token", 0, sent.count { "second" in it })
    }

    @Test fun aRequestOfTheNextAccountIsAnswered() = runBlocking {
        store.value = session("token-of-first", "1")
        val _ = client.search("song")
        client.signOut()
        store.value = session("token-of-second", "2")
        val _ = client.search("song")
        assertEquals(
            listOf("first", "second").map { "/v1/search with Bearer token-of-$it" },
            sent.toList()
        )
    }

    @Test fun aFailureOfTheConnectionStaysAFailureWhileTheAccountIsThere() = runBlocking {
        store.value = session("token-of-first", "1")
        server.shutdown()
        val failed = async(Dispatchers.IO) { runCatching { client.search("song") } }
        assertTrue(failed.end(), failed.end() !in setOf("ended", "answered", "still waiting"))
    }
}
