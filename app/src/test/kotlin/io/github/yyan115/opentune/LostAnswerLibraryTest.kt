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
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * The connection breaks after TIDAL made a change and before its answer arrived. The listener is
 * told that the connection failed, and the app sends nothing again. It loads the library, so that
 * the listener sees the change and does not make it a second time.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LostAnswerLibraryTest {
    private class Held(var value: Session?) : SessionStore {
        override fun read() = value
        override fun write(session: Session) {
            value = session
        }
        override fun clear() {
            value = null
        }
    }

    /** What TIDAL holds, and the changes that arrived there. */
    private class Account {
        val playlists = CopyOnWriteArrayList(listOf(playlist("p-1", "Mine")))
        val songs = CopyOnWriteArrayList<String>()
        val albums = CopyOnWriteArrayList<String>()
        val artists = CopyOnWriteArrayList<String>()
        val folders = CopyOnWriteArrayList<String>()
        val changes = CopyOnWriteArrayList<String>()
        val loads = AtomicInteger()

        /** Whether TIDAL answers a load of the saved albums with an error. */
        @Volatile var broken = false

        /** Holds the last list of a load back until it is opened. */
        @Volatile var gate: CountDownLatch? = null

        private val makes = mapOf(
            "POST /v1/users/$USER/playlists" to { playlists += playlist("p-2", "New") },
            "POST /v1/playlists/p-1" to { playlists[0] = playlist("p-1", "Yours") },
            "DELETE /v1/playlists/p-1" to { playlists.clear() },
            "POST /v1/playlists/p-1/items" to { songs += SONG },
            "POST /v1/users/$USER/favorites/albums" to {
                albums += """{"item":{"id":9,"title":"Album"}}"""
            },
            "POST /v1/users/$USER/favorites/artists" to {
                artists += """{"item":{"id":7,"name":"Artist"}}"""
            },
            "PUT /v2/my-collection/playlists/folders/create-folder" to { folders += FOLDER }
        )

        fun answer(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            val change = "${request.method} $path"
            if (request.method != "GET") {
                changes += change
                // A heart reaches a server that is down for changes.
                if (change !in makes) return MockResponse().setResponseCode(503)
                makes.getValue(change)()
                return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            }
            val body = body(path)
            // A look at a list asks for one item, and a load for as many as fit.
            if (request.requestUrl!!.queryParameter("limit") != "1") {
                if (broken && path.endsWith("/favorites/albums")) {
                    return MockResponse().setResponseCode(500)
                }
                if (path.endsWith("/favorites/artists")) {
                    loads.incrementAndGet()
                    gate?.await()
                }
            }
            return MockResponse().setHeader("ETag", "\"1\"").setBody(body)
        }

        private fun body(path: String): String = when {
            path.endsWith("/playlistsAndFavoritePlaylists") ->
                list(playlists.map { """{"type":"USER","playlist":$it}""" })

            path.endsWith("/playlists/folders") -> list(folders)

            path.endsWith("/favorites/albums") -> list(albums)

            path.endsWith("/favorites/artists") -> list(artists)

            path.endsWith("/playlists/p-1/items") -> list(songs)

            path.endsWith("/playlists/p-1") -> playlist("p-1", "Mine")

            else -> list(emptyList())
        }

        private fun list(items: List<String>) =
            """{"limit":100,"offset":0,"totalNumberOfItems":${items.size},"items":$items}"""

        private fun playlist(id: String, title: String) =
            """{"uuid":"$id","title":"$title","numberOfTracks":1,"creator":{"id":$USER}}"""
    }

    /** A change that the listener makes, and how the screen shows that TIDAL holds it. */
    private class Case(
        val name: String,
        val make: MainViewModel.() -> Unit,
        val shown: (AppState) -> Boolean
    )

    private val mine = Release("p-1", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = USER)
    private val cases = listOf(
        Case("a new playlist", { createCloudPlaylist("New") }) { state ->
            state.playlists.map(Release::id) == listOf("p-1", "p-2")
        },
        Case("a new name of the open playlist", { renamePlaylist(mine, "Yours") }) { state ->
            state.playlists.single().title == "Yours" && state.detail?.title == "Yours"
        },
        Case("a song in the open playlist", {
            addToPlaylist(mine, Track("42", "Song", "Artist"))
        }) { state -> state.detailTracks.map(Track::id) == listOf("42") },
        Case("a deleted playlist", { deletePlaylist(mine) }) { it.playlists.isEmpty() },
        Case("a saved album", { favoriteAlbum(Release("9", "Album", "Artist")) }) { state ->
            state.albums.map(Release::id) == listOf("9")
        },
        Case("a followed artist", {
            toggleFollow(Release("7", "Artist", "", type = ReleaseType.ARTIST))
        }) { state -> state.artists.map(Release::id) == listOf("7") },
        Case("a new folder", { createFolder("Jazz") }) { state ->
            state.folders[TidalClient.ROOT_FOLDER].orEmpty().map(Release::title) == listOf("Jazz")
        }
    )

    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val server = promptServer()
    private val store = ViewModelStore()

    @Volatile private var account = Account()

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = account.answer(request)
        }
        server.start()
        // The model asks for the playback service, which Robolectric does not run.
        val application = ApplicationProvider.getApplicationContext<Application>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(application).declareActionUnbindable(it) }
        app.settings.update { it.copy(checkUpdates = false, offline = false) }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                Held(Session("a", "r", System.currentTimeMillis() + 3_600_000, USER, "IN")),
                app.http,
                apiBase = server.url("/v1/").toString(),
                authBase = server.url("/oauth/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
        )
    }

    @After fun tearDown() {
        store.clear()
        app.replaceTidal(null)
        server.shutdown()
    }

    private fun await(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < end) { "$what: did not happen in 20 seconds" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** The main model with the page of the playlist open, after its first load of the library. */
    private fun model(): MainViewModel {
        store.clear()
        app.library.clearCache(USER)
        account = Account()
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val model = ViewModelProvider(store, factory)[MainViewModel::class.java]
        await("the first load") { account.loads.get() > 0 && !model.state.value.syncing }
        // The first message says that the player is not reachable, which is no part of this test.
        await("the message about the player") { model.state.value.message != null }
        model.messageShown()
        model.open(mine)
        await("the page of the playlist") { !model.state.value.opened.release!!.loading }
        return model
    }

    /** What the app does with its library when the listener makes the change. */
    private enum class Moment(val text: String) {
        IDLE("after a load that worked"),
        AFTER_A_FAILED_LOAD("after a load that failed"),
        DURING_A_LOAD("during a load that has read the lists already")
    }

    private fun bringTo(moment: Moment, model: MainViewModel) {
        when (moment) {
            Moment.IDLE -> Unit

            Moment.AFTER_A_FAILED_LOAD -> {
                account.broken = true
                model.sync()
                await("the load that fails") {
                    model.state.value.library.error != null && !model.state.value.syncing
                }
                account.broken = false
            }

            Moment.DURING_A_LOAD -> {
                val before = account.loads.get()
                account.gate = CountDownLatch(1)
                model.sync()
                await("the last list of the load") { account.loads.get() > before }
            }
        }
    }

    // Fixes: Library not showing a change that TIDAL made before the connection broke
    // Fixes the kind (table): Library not showing a change that TIDAL made before the connection broke
    @Test fun aChangeWhoseAnswerWasLostIsShownAndIsMadeOnce() {
        for (moment in Moment.entries) {
            for (case in cases) {
                val name = "${case.name} ${moment.text}"
                val model = model()
                assertEquals(name, false, case.shown(model.state.value))
                bringTo(moment, model)
                case.make(model)
                await("$name, the message") { model.state.value.message != null }
                val message = app.getString(R.string.error_connection)
                assertEquals(name, message, model.state.value.message)
                account.gate?.countDown()
                await("$name on the screen") { case.shown(model.state.value) }
                assertEquals("$name: ${account.changes}", 1, account.changes.size)
            }
        }
    }

    /** Waits until nothing that the model does with the account runs any more. */
    private fun awaitTheEndOfTheWork(model: MainViewModel) {
        val work = ReflectionHelpers.getField<Any>(model, "work")
        val jobs = ReflectionHelpers.getField<Job>(work, "jobs")
        await("the end of the work") { jobs.children.none() }
    }

    @Test fun aHeartThatCouldNotBeSentWaitsForTheNextLoadAndStartsNone() {
        val model = model()
        val loads = account.loads.get()
        model.favorite(Track("42", "Song", "Artist"))
        await("the message") { model.state.value.message != null }
        awaitTheEndOfTheWork(model)
        assertEquals(listOf("POST /v1/users/$USER/favorites/tracks"), account.changes)
        assertEquals("Loads of the library", loads, account.loads.get())
        assertEquals("The library was read well", null, model.state.value.library.error)
        assertEquals(mapOf("42" to true), app.library.pendingFavorites(USER))
    }

    private companion object {
        const val USER = "9"
        const val SONG =
            """{"type":"track","item":{"id":42,"title":"Song","artist":{"id":7,"name":"Artist"}}}"""
        const val FOLDER =
            """{"itemType":"FOLDER","name":"Jazz","data":{"id":"f1","totalNumberOfItems":0}}"""
    }
}
