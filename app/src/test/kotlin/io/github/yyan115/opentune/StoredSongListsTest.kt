package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.songsOf
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The songs of opened albums, playlists and mixes that the app keeps for offline mode. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StoredSongListsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val server = promptServer()

    @Before fun start() {
        // The one song of a list carries the number of the list.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val list = request.requestUrl!!.pathSegments.dropLast(1).last()
                return MockResponse().setBody("""{"items":[{"id":$list,"title":"Song"}]}""")
            }
        }
        server.start()
        val sessions = object : SessionStore {
            override fun read() =
                Session("access", "refresh", System.currentTimeMillis() + 3_600_000, "1", "US")

            override fun write(session: Session) = Unit

            override fun clear() = Unit
        }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                sessions,
                apiBase = server.url("/v1/").toString()
            )
        )
    }

    @After fun stop() {
        app.replaceTidal(null)
        server.shutdown()
    }

    private val types = listOf(ReleaseType.PLAYLIST, ReleaseType.ALBUM, ReleaseType.MIX)

    private fun release(number: Int) = Release(
        "$number",
        "List $number",
        "Artist",
        null,
        type = types[number % types.size]
    )

    private fun stored() = app.library.cacheKinds("1", "release:").size

    /** Older lists are judged behind the page, so the count is awaited. */
    private fun awaitStored(count: Int) = runUntil("$count lists") { stored() == count }

    // Fixes: Stored song lists of opened playlists growing without a limit
    // Fixes the kind (table): Stored song lists of opened playlists growing without a limit
    @Test fun theNewestListsAndThoseWithSongsOfThePhoneStay() {
        // The song of the first list is downloaded.
        val song = Track("1", "Song", "Artist", localUri = "file:///song")
        app.library.save(song)
        fun open(numbers: IntRange) = onTheSide("the lists ${numbers.first}") {
            for (number in numbers) {
                val _ = app.songsOf(release(number), false)
            }
        }
        open(1..KEPT)
        assertEquals(KEPT, stored())
        // The first list is older than the newest ones and stays for its song.
        open(KEPT + 1..KEPT + 1)
        assertEquals(KEPT + 1, stored())
        open(KEPT + 2..OPENED)
        awaitStored(KEPT + 1)
        val offline = onTheSide("offline") { app.songsOf(release(1), true) }
        assertEquals(listOf("1"), offline?.map { it.id })
        assertEquals(1, onTheSide("the last") { app.songsOf(release(OPENED), false) }?.size)
        assertEquals(KEPT + 1, stored())
    }

    /**
     * The lists that an earlier version stored without a limit are cut at the start of the app, and
     * not while a page opens, which judges the one list that leaves the newest.
     */
    // Fixes: Stored song lists of opened playlists growing without a limit
    @Test fun theOlderListsOfAnEarlierVersionGoAtTheStart() {
        app.library.save(Track("1", "Song", "Artist", localUri = "file:///song"))
        fun list(number: Int) = JsonCodec.encodeTracks(listOf(Track("$number", "Song", "Artist")))
        for (number in 1..OPENED) app.library.cache("1", "release:ALBUM:$number", list(number))
        // Stored by an earlier version, which did not count them.
        app.library.songListsStored.set(0)
        onTheSide("one page") { val _ = app.songsOf(release(OPENED + 1), false) }
        assertTrue("The background", AppThreads.awaitFree(LIMIT_SECONDS * 1_000L))
        assertEquals("Only the list that left the newest", OPENED, stored())
        var next = startedAgain(app, app.baseContext) { it.replaceTidal(null) }
        runUntil("the older lists") { next.library.cacheKinds("1", "release:").size == KEPT + 1 }
        // A start within the week of that pass judges nothing again.
        next.library.cache("1", "release:ALBUM:later", list(OPENED + 2))
        val after = next.library.cacheKinds("1", "release:").size
        next = startedAgain(next, app.baseContext) { it.replaceTidal(null) }
        assertTrue("The background", AppThreads.awaitFree(LIMIT_SECONDS * 1_000L))
        assertEquals(after, next.library.cacheKinds("1", "release:").size)
        next.background.cancel()
    }

    private companion object {
        const val KEPT = 300
        const val OPENED = 400
    }
}
