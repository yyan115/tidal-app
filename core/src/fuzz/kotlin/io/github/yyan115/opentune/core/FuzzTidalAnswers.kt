package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.FuzzTest
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Each request of the client of TIDAL, and the check of a token of a scrobbling server, with the
 * answer that the fuzzer makes. The first byte of the input chooses the request and the other bytes
 * are the answer, so the test reaches the readers as the app does, with the pages of a long list.
 * A list that never ends is found by the number of its requests.
 */
class FuzzTidalAnswers {
    private val json = "application/json".toMediaType()
    private var answer = "{}"
    private var token = "{}"
    private var requests = 0

    private val http = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            check(++requests <= MAX_REQUESTS) { "The client asked $requests times for one list" }
            val body = if (chain.request().url.encodedPath.endsWith("/token")) token else answer
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody(json)).build()
        }
    ).build()

    private class Sessions(var session: Session?) : SessionStore {
        override fun read() = session
        override fun write(session: Session) {
            this.session = session
        }
        override fun clear() {
            session = null
        }
    }

    private fun client(expiresAt: Long = Long.MAX_VALUE) = TidalClient({
        ClientIdentity("id", "secret")
    }, Sessions(Session("access", "refresh", expiresAt, "1", "US")), http)

    private val album = Release("1", "Album", "Artist")

    /** The requests, in the order of the numbers that the first byte of an input is taken by. */
    private val reads = listOf<suspend (TidalClient) -> Any?>(
        { it.search("words") },
        { it.allFavorites() },
        { it.probeLibrary() },
        { it.trackRadio("1") },
        { it.allTracks(album) },
        { it.allTracks(album.copy(type = ReleaseType.PLAYLIST)) },
        { it.mixTracks("1") },
        { it.artistTopTracks("1") },
        { it.allFavoriteAlbums() },
        { it.allPlaylists() },
        { it.artistAlbums("1") },
        { it.followedArtists() },
        { it.track("1") },
        { it.release(ReleaseType.ALBUM, "1") },
        { it.release(ReleaseType.ARTIST, "1") },
        { it.release(ReleaseType.PLAYLIST, "1") },
        { it.release(ReleaseType.VIDEO, "1") },
        { it.page("pages/any") },
        { it.playlistFolder() },
        { it.lyrics("1") },
        { it.credits("track", "1") },
        { it.stream("1", AudioQuality.HI_RES_LOSSLESS) },
        { it.videoUrl("1") }
    )

    /**
     * A read of a list makes a request for each page, and each answer is parsed. The allocation of
     * the read grows with the number of requests, and a single large allocation is still found.
     */
    private fun budget() = Reader.MAX_ALLOCATION + requests * ALLOCATION_OF_A_REQUEST

    // Fixes the kind (generated): Saved songs not loading when a date in an answer of TIDAL is out of range
    @FuzzTest fun requests(data: ByteArray?) = Reader.reading(
        data,
        *Reader.cleanFailures,
        budget = ::budget
    ) {
        if (it.isEmpty()) return@reading null
        answer = Reader.text(it, 1)
        requests = 0
        runBlocking { reads[(it[0].toInt() and 0xFF) % reads.size](client()) }
    }

    @FuzzTest fun renewedSignIn(text: ByteArray?) = Reader.readingText(
        text,
        *Reader.cleanFailures,
        budget = ::budget
    ) {
        token = it
        answer = "{}"
        requests = 0
        runBlocking { client(expiresAt = 0).probeLibrary() }
    }

    /**
     * The check shows the listener a message for a failure of the service or of the connection,
     * and for nothing else, so a JSON error is not a clean error here.
     */
    @FuzzTest fun tokenCheckOfAScrobblingServer(text: ByteArray?) = Reader.readingText(
        text,
        ServiceException::class,
        java.io.IOException::class
    ) {
        answer = it
        requests = 0
        ListenBrainzClient(http, { "https://listenbrainz.example" }, { "token" }).validate()
    }

    @FuzzTest fun signInCallback(query: ByteArray?) = Reader.readingText(
        query,
        *Reader.cleanFailures,
        budget = ::budget
    ) {
        token = """{"access_token":"a","refresh_token":"r","token_type":"Bearer","expires_in":1}"""
        answer = "{}"
        requests = 0
        val client = TidalClient({ ClientIdentity("id", "secret") }, Sessions(null), http)
        val login = client.beginPkce()
        runBlocking {
            client.completePkce(login, "${SignInCallback.NATIVE}?state=${login.state}&$it")
        }
    }

    private companion object {
        const val MAX_REQUESTS = 1_000
        const val ALLOCATION_OF_A_REQUEST = 2L * 1024 * 1024
    }
}
