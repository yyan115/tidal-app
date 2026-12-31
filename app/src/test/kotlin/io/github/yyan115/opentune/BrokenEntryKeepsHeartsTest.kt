package io.github.yyan115.opentune

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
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
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.songsOf
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * TIDAL sends a list of the account with one entry that cannot be read. The entry can be any of
 * the items that the phone knows, so none of them loses its heart or leaves a list.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BrokenEntryKeepsHeartsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val server = promptServer()
    private val screens = ViewModelStore()

    /** What TIDAL answers with: the second item of every list is whole, broken or gone. */
    private enum class Second { WHOLE, BROKEN, GONE }

    @Volatile private var second = Second.WHOLE

    private fun list(first: String, whole: String, broken: String): String {
        val entries = listOfNotNull(
            first,
            whole.takeIf { second == Second.WHOLE },
            broken.takeIf { second == Second.BROKEN }
        )
        val total = entries.size
        return """{"totalNumberOfItems":$total,"items":$entries}"""
    }

    private fun answer(path: String): String = when {
        path.endsWith("/favorites/tracks") -> list(
            """{"item":{"id":1,"title":"One"}}""",
            """{"item":{"id":2,"title":"Two"}}""",
            """{"item":{"title":"Two"}}"""
        )

        path.endsWith("/favorites/albums") -> list(
            """{"item":{"id":9,"title":"Album"}}""",
            """{"item":{"id":10,"title":"Other album"}}""",
            """{"item":{"title":"Other album"}}"""
        )

        path.endsWith("/favorites/artists") -> list(
            """{"item":{"id":7,"name":"Artist"}}""",
            """{"item":{"id":8,"name":"Other artist"}}""",
            """{"item":{"name":"Other artist"}}"""
        )

        path.endsWith("/playlistsAndFavoritePlaylists") -> list(
            """{"playlist":{"uuid":"p-1","title":"One"}}""",
            """{"playlist":{"uuid":"p-2","title":"Two"}}""",
            """{"playlist":{"title":"Two"}}"""
        )

        path.endsWith("/playlists/folders") -> list(
            """{"itemType":"FOLDER","name":"Jazz","data":{"id":"f1"}}""",
            """{"itemType":"FOLDER","name":"Soul","data":{"id":"f2"}}""",
            """{"itemType":"FOLDER","name":"Soul","data":{}}"""
        )

        path.endsWith("/playlists/p-1/items") -> list(
            """{"item":{"id":11,"title":"Eleven"}}""",
            """{"item":{"id":12,"title":"Twelve"}}""",
            """{"item":{"title":"Twelve"}}"""
        )

        else -> """{"totalNumberOfItems":0,"items":[]}"""
    }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setBody(answer(request.requestUrl!!.encodedPath))
        }
        server.start()
        // The model asks for the playback service, which Robolectric does not run.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        app.settings.update { it.copy(checkUpdates = false, offline = false) }
        val sessions = object : SessionStore {
            override fun read() =
                Session("a", "r", System.currentTimeMillis() + 3_600_000, "1", "US")

            override fun write(session: Session) = Unit

            override fun clear() = Unit
        }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                sessions,
                apiBase = server.url("/v1/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
        )
    }

    @After fun stop() {
        screens.clear()
        app.replaceTidal(null)
        server.shutdown()
    }

    private val playlist = Release("p-1", "One", "", type = ReleaseType.PLAYLIST)

    /** A load of the library, and of the songs of the playlist. */
    private fun MainViewModel.load(with: Second) {
        second = with
        sync()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        runUntil("the load of $with") { !state.value.syncing }
        val _ = onTheSide("the playlist of $with") { app.songsOf(playlist, false) }
    }

    private class Seen(
        val hearts: List<String>,
        val saved: Boolean,
        val albums: List<String>,
        val artists: List<String>,
        val playlists: List<String>,
        val folders: List<String>,
        val songs: List<String>
    )

    private fun MainViewModel.seen() = Seen(
        state.value.favorites.map(Track::id).sorted(),
        app.library.isFavorite("2"),
        state.value.albums.map(Release::id),
        state.value.artists.map(Release::id),
        state.value.playlists.map(Release::id),
        state.value.folders[TidalClient.ROOT_FOLDER].orEmpty().map(Release::id),
        JsonCodec.decodeTracks(app.library.cache("1", "release:PLAYLIST:p-1")!!).map(Track::id)
    )

    @Test fun aListWithABrokenEntryTakesNothingAwayAndAWholeOneDoes() {
        app.library.setFavorite(Track("2", "Two", "Artist", localUri = "content://x/2"), true)
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        runUntil("the first load") {
            model.state.value.library.read && !model.state.value.syncing &&
                model.state.value.albums.size == 2
        }
        model.load(Second.WHOLE)
        for (round in 1..2) {
            model.load(Second.BROKEN)
            with(model.seen()) {
                assertEquals("Hearts $round", listOf("1", "2"), hearts)
                assertEquals("Heart of the song $round", true, saved)
                assertEquals("Albums $round", listOf("9", "10"), albums)
                assertEquals("Artists $round", listOf("7", "8"), artists)
                assertEquals("Playlists $round", listOf("p-1", "p-2"), playlists)
                assertEquals("Folders $round", listOf("f1", "f2"), folders)
                assertEquals("Songs $round", listOf("11", "12"), songs)
            }
        }
        model.load(Second.GONE)
        with(model.seen()) {
            assertEquals("Hearts of a whole list", listOf("1"), hearts)
            assertEquals("Heart of the removed song", false, saved)
            assertEquals(listOf("9"), albums)
            assertEquals(listOf("7"), artists)
            assertEquals(listOf("p-1"), playlists)
            assertEquals(listOf("f1"), folders)
            assertEquals(listOf("11"), songs)
        }
    }
}
