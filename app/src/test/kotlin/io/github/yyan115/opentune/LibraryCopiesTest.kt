package io.github.yyan115.opentune

import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.ui.AccountWork
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LibraryCopies
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * The listener changes the library, and the app starts again without a connection. The library and
 * the lists of a car then show the change, because each change is in the copies on the device.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LibraryCopiesTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val models = ViewModelStore()

    /** The requests that changed something, each as its method and path. */
    private val changes = CopyOnWriteArrayList<String>()
    private var inFolder = false

    private val sessions = object : SessionStore {
        override fun read() = Session("token", "r", Long.MAX_VALUE, USER, "US")
        override fun write(session: Session) = Unit
        override fun clear() = Unit
    }

    // Fixes the kind (table): Saved album or followed artist gone for a minute when saved while the library loaded
    @Test fun aListThatChangesWhileItLoadsIsLoadedThreeTimesAtMost() = runBlocking {
        val copies = LibraryCopies(app, AccountWork(CoroutineScope(EmptyCoroutineContext)))
        for ((changed, loads) in listOf(0 to 1, 1 to 2, 2 to 3, 3 to 3)) {
            var asked = 0
            val shown = mutableListOf<List<Release>>()
            copies.load(LibraryList.Albums, "albums", {
                if (++asked <= changed) copies.keep(AppState(), LibraryList.Albums)
                listOf(Release("$asked", "Album $asked", "", type = ReleaseType.ALBUM))
            }, { val _ = shown.add(it) }) { shown.last() }
            assertEquals("Loads after $changed changes", loads, asked)
            assertEquals("Only the last answer is shown", listOf("$loads"), shown.map { it[0].id })
            val copy = checkNotNull(app.library.cache(USER, "albums"))
            assertEquals("The copy is what is shown", shown.last(), JsonCodec.decodeReleases(copy))
        }
    }

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val http = OkHttpClient.Builder().addInterceptor(::answer).build()
        app.replaceTidal(TidalClient({ ClientIdentity("", "") }, sessions, http))
        // The songs of the tests are downloaded, so that a car lists them in offline mode as well.
        listOf("5" to "Song", "6" to "Tune").forEach { (id, title) ->
            app.library.save(Track(id, title, "Artist", localUri = "file:///$id.flac"))
        }
    }

    @After fun close() {
        models.clear()
        app.replaceTidal(null)
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        if (request.method != "GET") changes += "${request.method} $path"
        val body = when {
            request.method == "POST" && path.endsWith("/playlists") -> playlist("p-9", "New one")

            request.method != "GET" -> "{}"

            path.endsWith("/playlistsAndFavoritePlaylists") -> list(
                """{"type":"USER","playlist":${playlist("p-1", "Mine")}}""",
                """{"type":"USER","playlist":${playlist("p-2", "Other")}}"""
            )

            path.endsWith("/playlists/folders") -> folderOf(request)

            path.endsWith("/favorites/albums") -> list("""{"item":{"id":1,"title":"Album"}}""")

            path.endsWith("/favorites/artists") -> list("""{"item":{"id":7,"name":"Artist"}}""")

            path.endsWith("/favorites/tracks") -> list("""{"item":{"id":5,"title":"Song"}}""")

            else -> list()
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
            .message("OK").header("ETag", "\"1\"").body(body.toResponseBody(null)).build()
    }

    /** The playlists of a folder. With [inFolder], Mine is in a folder of its own. */
    private fun folderOf(request: Request): String {
        val mine = """{"itemType":"PLAYLIST","data":${playlist("p-1", "Mine")}}"""
        val other = """{"itemType":"PLAYLIST","data":${playlist("p-2", "Other")}}"""
        val folder = """{"itemType":"FOLDER","name":"Sub","trn":"trn:folder:f-1",""" +
            """"data":{"id":"f-1","totalNumberOfItems":1}}"""
        return when {
            !inFolder -> list(mine, other)
            request.url.queryParameter("folderId") == "f-1" -> list(mine)
            else -> list(folder, other)
        }
    }

    private fun list(vararg items: String) =
        """{"items":[${items.joinToString()}],"totalNumberOfItems":${items.size}}"""

    private fun playlist(id: String, title: String) =
        """{"uuid":"$id","title":"$title","numberOfTracks":1,"creator":{"id":$USER}}"""

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!condition()) {
            assertTrue("After 20 s: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    /** The app after a start. With a connection it loads the library first. */
    private fun start(offline: Boolean): MainViewModel {
        models.clear()
        app.settings.update { it.copy(offline = offline, checkUpdates = false) }
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val model = ViewModelProvider(models, factory)[MainViewModel::class.java]
        until("the start") { model.state.value.library.read }
        if (!offline) {
            until("the library") {
                val state = model.state.value
                !state.syncing && state.artists.isNotEmpty() && state.folders.isNotEmpty()
            }
        }
        awaitTheWork(model)
        return model
    }

    private fun awaitTheWork(model: MainViewModel) {
        val work = ReflectionHelpers.getField<Any>(model, "work")
        val jobs = ReflectionHelpers.getField<Job>(work, "jobs")
        until("the end of the work") { jobs.children.none() }
    }

    /** The lists of the library, each with the titles of its rows. */
    private fun shown(model: MainViewModel) = with(model.state.value) {
        mapOf(
            "songs" to favorites.map { it.title },
            "albums" to albums.map { it.title },
            "artists" to artists.map { it.title },
            "playlists" to playlists.map { it.title },
            "tab of the playlists" to folders.values.flatten().map { it.title }
        )
    }

    private fun inTheCar(list: String) = runBlocking {
        BrowseTree(app).children(list).map { it.mediaMetadata.title.toString() }
    }

    // Fixes: Library change missing in a car and in offline mode after a restart
    // Fixes the kind (table): Library change missing in a car and in offline mode after a restart
    @Test fun everyChangeIsThereAfterAStartWithoutAConnection() {
        fun release(id: String, title: String, type: ReleaseType) =
            Release(id, title, "", type = type, ownerId = USER)
        val mine = release("p-1", "Mine", ReleaseType.PLAYLIST)
        val album = release("1", "Album", ReleaseType.ALBUM)
        val artist = release("7", "Artist", ReleaseType.ARTIST)
        val changes = mapOf<String, MainViewModel.() -> Unit>(
            "a saved album" to { favoriteAlbum(release("2", "Second", ReleaseType.ALBUM)) },
            "a removed album" to { favoriteAlbum(album) },
            "a saved playlist" to
                { favoritePlaylist(release("p-3", "Next", ReleaseType.PLAYLIST)) },
            "a removed playlist" to { favoritePlaylist(mine) },
            "a new playlist" to { createCloudPlaylist("New one") },
            "a new name" to { renamePlaylist(mine, "Yours") },
            "a deleted playlist" to { deletePlaylist(mine) },
            "a followed artist" to { toggleFollow(release("8", "Band", ReleaseType.ARTIST)) },
            "an artist not followed any more" to { toggleFollow(artist) },
            "a saved song" to { favorite(Track("6", "Tune", "Artist")) },
            "a removed song" to { favorite(Track("5", "Song", "Artist")) }
        )
        for ((name, change) in changes) {
            val model = start(offline = false)
            val before = shown(model)
            model.change()
            awaitTheWork(model)
            val after = shown(model)
            assertTrue("$name changes the library", before != after)
            assertEquals(
                "$name on the tab of the playlists",
                after.getValue("playlists").sorted(),
                after.getValue("tab of the playlists")
            )
            assertEquals(name, after, shown(start(offline = true)))
            val car = listOf(BrowseTree.FAVORITES, BrowseTree.ALBUMS, BrowseTree.PLAYLISTS)
            assertEquals(
                "$name in a car",
                listOf("songs", "albums", "playlists").map(after::getValue),
                car.map(::inTheCar)
            )
        }
    }

    @Test fun aSongThatLosesItsHeartWithoutAConnectionLeavesTheListOfTheCar() {
        val _ = start(offline = false)
        val model = start(offline = true)
        assertEquals(listOf("Song"), inTheCar(BrowseTree.FAVORITES))
        model.favorite(Track("5", "Song", "Artist"))
        awaitTheWork(model)
        assertEquals(emptyList<String>(), inTheCar(BrowseTree.FAVORITES))
    }

    /** The names in the folder ${"f-1"} and at the top level of the tab of the playlists. */
    private fun tab(model: MainViewModel) = model.state.value.folders
        .mapValues { (_, rows) -> rows.map { it.title } }

    private fun mine() = Release("p-1", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = USER)

    // Fixes: Library change missing in a car and in offline mode after a restart
    @Test fun aChangeGoesIntoAFolderThatWasOpenedEarlierAndNotNow() {
        inFolder = true
        val changes = mapOf<String, Pair<MainViewModel.() -> Unit, List<String>>>(
            "a new name" to Pair({ renamePlaylist(mine(), "Yours") }, listOf("Yours")),
            "a deleted playlist" to Pair({ deletePlaylist(mine()) }, emptyList()),
            "a removed playlist" to Pair({ favoritePlaylist(mine()) }, emptyList())
        )
        for ((name, row) in changes) {
            val (change, inside) = row
            val first = start(offline = false)
            val _ = first.loadFolder("f-1")
            awaitTheWork(first)
            // The folder is not opened in this session.
            val model = start(offline = false)
            model.change()
            awaitTheWork(model)
            assertEquals("$name at the top", listOf("Sub", "Other"), tab(model)["root"])
            val later = start(offline = true)
            val _ = later.loadFolder("f-1")
            awaitTheWork(later)
            assertEquals("$name in the folder", inside, tab(later)["f-1"])
            assertEquals("$name at the top later", listOf("Sub", "Other"), tab(later)["root"])
        }
    }

    @Test fun aNewNameOfAPlaylistInAFolderThatWasNeverOpenedLeavesTheTopLevelAlone() {
        inFolder = true
        val model = start(offline = false)
        model.renamePlaylist(mine(), "Yours")
        awaitTheWork(model)
        assertEquals(mapOf("root" to listOf("Sub", "Other")), tab(model))
        assertEquals(mapOf("root" to listOf("Sub", "Other")), tab(start(offline = true)))
    }

    /** The tap after a tap on the same heart does not wait until the copy is written. */
    @Test fun aSecondTapOnAnAlbumDoesNotWaitForTheCopy() {
        val model = start(offline = false)
        val album = Release("1", "Album", "", type = ReleaseType.ALBUM, ownerId = USER)
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Nothing can be written to the library while another thread holds it.
        val holder = thread {
            synchronized(app.library) {
                locked.countDown()
                release.await()
            }
        }
        locked.await()
        try {
            model.favoriteAlbum(album)
            until("the album is removed") { model.state.value.albums.isEmpty() }
            model.favoriteAlbum(album)
            until("the second change reaches TIDAL") {
                changes.count { it.startsWith("POST") && it.endsWith("/favorites/albums") } == 1
            }
        } finally {
            release.countDown()
            holder.join()
        }
        awaitTheWork(model)
        assertEquals(listOf("Album"), app.library.cache(USER, "albums")?.let(::titles))
    }

    private fun titles(releases: String) = JsonCodec.decodeReleases(releases).map { it.title }

    /** A function that changes a list of the account on the screen keeps its copy as well. */
    @Test fun noFunctionOfTheModelChangesAListWithoutItsCopy() {
        val folder = "src/main/kotlin/io/github/yyan115/opentune/ui"
        val code = SourceText.code(File(folder, "MainViewModel.kt").readText())
        val functions = code.split(Regex("""\n    (?=(?:@\w+ )*(?:\w+ )*fun )""")).drop(1)
        val change = Regex("""\b(?:albums|artists|playlists) = it\.""")
        val found = functions.filter { change.containsMatchIn(it) }
        assertTrue("Only ${found.size} functions change a list", found.size >= 6)
        val without = found.filterNot { "copies.keep(" in it }
            .map { it.substringAfter("fun ").substringBefore('(') }
        assertEquals("Functions without the copy", emptyList<String>(), without)
    }

    private companion object {
        const val USER = "9"
    }
}
