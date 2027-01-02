package io.github.yyan115.opentune

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.deviceRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A page of a playlist or album keeps its songs while it loads again, and loads again when offline
 * mode changes.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlaylistPageStaysTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val models = ViewModelStore()
    private val watching = CoroutineScope(Dispatchers.Unconfined)
    private val model by lazy {
        ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[
            MainViewModel::class.java
        ].also(::awaitTheMissingPlayer)
    }

    /** TIDAL holds two songs on the album. */
    private val albumSongs = """{"totalNumberOfItems":2,"items":[
        {"id":1,"title":"One","duration":30,"artists":[{"id":1,"name":"Artist"}]},
        {"id":2,"title":"Two","duration":30,"artists":[{"id":1,"name":"Artist"}]}]}"""

    @Before fun start() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test", "test") },
                object : SessionStore {
                    override fun read() =
                        Session("access", "refresh", Long.MAX_VALUE / 2, "9", "US")
                    override fun write(session: Session) = Unit
                    override fun clear() = Unit
                },
                answeringClient { chain ->
                    val path = chain.request().url.encodedPath
                    val body = if (path.endsWith("albums/5/tracks")) albumSongs else "{}"
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").body(body.toResponseBody(null)).build()
                }
            )
        )
    }

    @After fun close() {
        watching.cancel()
        models.clear()
        app.replaceTidal(null)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited too long for $what" }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun shown() = model.state.value.opened.release?.tracks.orEmpty().map(Track::id)

    private fun song(id: String) = Track(id, "Song $id", "Artist")

    // Fixes the kind (table): Playlist jumping back to the top after a song was moved, removed or added
    @Test fun noChangeOfAPlaylistEmptiesItsPage() {
        val made = app.library.createPlaylist("Walks")
        listOf("1", "2", "3").forEach { app.library.addToPlaylist(made.id, song(it)) }
        val playlist = deviceRelease(made)
        model.open(playlist)
        waitFor("the songs") { shown() == listOf("1", "2", "3") }
        val empty = mutableListOf<Int>()
        watching.launch { model.state.collect { if (shown().isEmpty()) empty += 1 } }
        val changes = listOf(
            { val _ = model.moveInPlaylist(playlist, 2, -1) } to listOf("1", "3", "2"),
            { val _ = model.removeFromPlaylist(playlist, song("3"), 1) } to listOf("1", "2"),
            { val _ = model.addToPlaylist(playlist, song("4")) } to listOf("1", "2", "4")
        )
        changes.forEach { (change, after) ->
            change()
            waitFor("the change to $after") {
                shown() == after && model.state.value.opened.release?.loading == false
            }
        }
        assertEquals(emptyList<Int>(), empty)
    }

    private var refused = false
    private val held = java.util.concurrent.Semaphore(0)
    private var holds = false
    private val mine = Release("list", "Mine", "", ownerId = "9", type = ReleaseType.PLAYLIST)

    /** A playlist of the account with three songs, whose answers a test refuses or holds. */
    private fun servePlaylist() {
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test", "test") },
                object : SessionStore {
                    override fun read() =
                        Session("access", "refresh", Long.MAX_VALUE / 2, "9", "US")
                    override fun write(session: Session) = Unit
                    override fun clear() = Unit
                },
                answeringClient { chain ->
                    val request = chain.request()
                    val items = request.url.encodedPath.endsWith("playlists/list/items")
                    val page = items && request.method == "GET" &&
                        request.url.queryParameter("limit") != "1"
                    if (page && holds) held.acquire()
                    val offset = request.url.queryParameter("offset")?.toInt() ?: 0
                    val songs = (1..3).drop(offset).take(
                        request.url.queryParameter("limit")?.toInt() ?: 100
                    ).joinToString(",") {
                        """{"item":{"id":$it,"title":"Song $it","duration":30,
                            "artists":[{"id":1,"name":"Artist"}]},"type":"track"}"""
                    }
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(if (page && refused) 500 else 200).message("Answered")
                        .header("ETag", "\"1\"")
                        .body(
                            """{"totalNumberOfItems":3,"items":[$songs]}""".toResponseBody(null)
                        ).build()
                }
            )
        )
        model.open(mine)
        waitFor("the songs") { shown() == listOf("1", "2", "3") }
    }

    @Test fun aReloadThatFailsLeavesTheSongsOnThePageAndSaysWhy() {
        servePlaylist()
        refused = true
        val _ = model.removeFromPlaylist(mine, song("2"), 1)
        waitFor("the failed load") {
            model.state.value.opened.release?.error != null
        }
        assertEquals(listOf("1", "3"), shown())
        assertEquals(model.state.value.opened.release?.error, model.state.value.message)
    }

    @Test fun aMovedSongStandsInItsPlaceBeforeThePageHasLoadedAgain() {
        servePlaylist()
        holds = true
        val _ = model.moveInPlaylist(mine, 2, -1)
        waitFor("the move on the page") { shown() == listOf("1", "3", "2") }
        assertEquals(true, model.state.value.opened.release?.loading)
        held.release(10)
    }

    // Fixes the kind (table): Playlist opened in offline mode staying short after offline mode is off
    @Test fun anOpenPageFollowsOfflineModeBothWays() {
        app.settings.update { it.copy(offline = true) }
        app.library.save(
            Track("1", "One", "Artist", albumId = "5", localUri = "file:///one.flac")
        )
        waitFor("offline mode") { model.state.value.settings.offline }
        model.open(Release("5", "Album", "Artist", type = ReleaseType.ALBUM))
        waitFor("the song on the phone") { shown() == listOf("1") }
        listOf(false to listOf("1", "2"), true to listOf("1")).forEach { (offline, songs) ->
            app.settings.update { it.copy(offline = offline) }
            waitFor("the songs with offline mode $offline") { shown() == songs }
        }
    }
}
