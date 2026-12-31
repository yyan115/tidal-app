package io.github.yyan115.opentune

import android.app.Application
import android.net.ConnectivityManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.LocalNetworkEpoch
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PagesViewModel
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.robolectric.Shadows.shadowOf

/**
 * The whole app on the build machine with a TIDAL that a test fills, for tests that do on the
 * screen what a listener does and look at what they get.
 */
@UnstableApi
internal class AppStage(
    private val compose: ComposeContentTestRule,
    private val activity: () -> ComponentActivity
) {
    val app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val server = promptServer()

    /** What TIDAL answers in place of its usual answer to a request such as "GET search". */
    @Volatile var instead: (String) -> MockResponse? = { null }

    /** Runs before TIDAL answers a request, so that a test can hold the answer. */
    @Volatile var before: (String) -> Unit = {}

    /** While it is true, every request fails as it does without a connection. */
    @Volatile var lost = false

    /** Each request as its method and path, with the query. */
    val requests = CopyOnWriteArrayList<String>()

    val saved = CopyOnWriteArrayList<Int>()
    val albums = CopyOnWriteArrayList<Int>()
    val artists = CopyOnWriteArrayList<Int>()

    /** The playlists of the listener by id, with their titles. */
    val playlists = CopyOnWriteArrayList<Pair<String, String>>()
    val songs = ConcurrentHashMap<String, CopyOnWriteArrayList<Int>>()

    /** The rows of each playlist folder, as TIDAL sends them. */
    val folders = ConcurrentHashMap<String, List<String>>()

    /** The pages of TIDAL by their path, such as "pages/artist". */
    val pages = ConcurrentHashMap<String, String>()

    /** The network that the screens see. A new number tells them that the connection is back. */
    private val network = mutableIntStateOf(0)

    private val models by lazy {
        ViewModelProvider(activity(), ViewModelProvider.AndroidViewModelFactory(app))
    }
    val model get() = models[MainViewModel::class.java]
    val pageModel get() = models[PagesViewModel::class.java]

    private val session = object : SessionStore {
        override fun read() = Session("a", "r", System.currentTimeMillis() + 3_600_000, "9", "US")
        override fun write(session: Session) = Unit
        override fun clear() = Unit
    }

    fun start() {
        // The model asks for the playback service, which does not run here.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        app.settings.update {
            it.copy(
                welcomeDone = true,
                setupPending = false,
                checkUpdates = false,
                offline = false,
                bitPerfect = false
            )
        }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                session,
                app.http,
                apiBase = server.url("/v1/").toString(),
                authBase = server.url("/oauth/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
        )
    }

    /** Draws the app, and waits for the library unless [wait] is false. */
    fun show(wait: Boolean = true) {
        val _ = pageModel
        val _ = model
        compose.setContent {
            val state by model.state.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalNetworkEpoch provides network.intValue) {
                OpenTuneTheme("dark") {
                    OpenTuneRoot(model, state)
                }
            }
        }
        if (wait) untilLoaded("the library is read")
    }

    /** Waits until a load of the library ran to its end, which the list of artists is. */
    fun untilLoaded(what: String, loads: Int = 1) = until(what) {
        asked("favorites/artists?limit=100") >= loads && !model.state.value.syncing &&
            app.http.dispatcher.runningCallsCount() == 0
    }

    fun close() {
        app.settings.update { it.copy(offline = false, bitPerfect = false) }
        app.replaceTidal(null)
        server.shutdown()
    }

    /** The connection that was lost is back. */
    fun connectionReturns() {
        lost = false
        // Also while the screen is away, which draws nothing and never counts as idle.
        compose.runOnUiThread {
            network.intValue++
            val manager = app.getSystemService(ConnectivityManager::class.java)
            shadowOf(manager).networkCallbacks.toList().forEach {
                it.onAvailable(checkNotNull(manager.activeNetwork))
            }
        }
    }

    /** Waits for [condition] while the main thread works, and says [what] did not come. */
    fun until(what: String, condition: () -> Boolean) = try {
        compose.waitUntil(10_000) {
            // A field with a blinking cursor never comes to rest, so its test moves the clock.
            if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            condition()
        }
    } catch (error: ComposeTimeoutException) {
        throw AssertionError("$what, after ${requests.takeLast(12)}", error)
    }

    fun text(id: Int, vararg values: Any): String = activity().getString(id, *values)

    /** How often TIDAL was asked for the path [part]. */
    fun asked(part: String) = requests.count { part in it }

    private fun answer(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val path = url.encodedPath.removePrefix("/v1/").removePrefix("/v2/")
        val name = "${request.method} $path"
        // Without the country and the language, which every request carries.
        val query = url.query?.split('&')
            ?.filterNot { it.startsWith("countryCode=") || it.startsWith("locale=") }
        val line = name + query?.takeIf { it.isNotEmpty() }?.joinToString("&", "?").orEmpty()
        requests += line
        before(line)
        if (lost) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        instead(line)?.let { return it }
        if (request.method != "GET") return change(request, path)
        pages[path]?.let { return MockResponse().setBody(it) }
        val offset = url.queryParameter("offset")?.toInt() ?: 0
        val limit = url.queryParameter("limit")?.toInt() ?: 100
        fun list(rows: List<String>) = MockResponse().setBody(
            """{"totalNumberOfItems":${rows.size},"items":[${
                rows.drop(offset).take(limit).joinToString(",")
            }]}"""
        )
        val playlist = path.removePrefix("playlists/").substringBefore('/')
        return when {
            path == "users/9/favorites/tracks" -> list(saved.map { """{"item":${song(it)}}""" })

            path == "users/9/favorites/albums" ->
                list(albums.map { """{"item":{"id":$it,"title":"Album $it"}}""" })

            path == "users/9/favorites/artists" ->
                list(artists.map { """{"item":{"id":$it,"name":"Artist $it"}}""" })

            path == "users/9/playlistsAndFavoritePlaylists" -> list(
                playlists.map { """{"type":"USER","playlist":${playlist(it.first, it.second)}}""" }
            )

            path == "my-collection/playlists/folders" -> MockResponse().setBody(
                """{"items":[${
                    folders[url.queryParameter("folderId")].orEmpty().joinToString(",")
                }]}"""
            )

            path == "playlists/$playlist/items" ->
                list(songs[playlist].orEmpty().map { """{"type":"track","item":${song(it)}}""" })

            path == "playlists/$playlist" -> MockResponse().addHeader("ETag", "\"1\"")
                .setBody("""{"uuid":"$playlist"}""")

            else -> list(emptyList())
        }
    }

    private fun change(request: RecordedRequest, path: String): MockResponse {
        val id = path.substringAfterLast('/').toIntOrNull()
        val uuid = URLDecoder.decode(request.body.readUtf8().substringAfter('='), "UTF-8")
            .substringBefore('&')
        val sent = uuid.toIntOrNull()
        val lists = mapOf("tracks" to saved, "albums" to albums, "artists" to artists)
        for ((kind, rows) in lists) {
            if (request.method == "POST" && path == "users/9/favorites/$kind") {
                rows.addIfAbsent(sent)
            }
            if (request.method == "DELETE" && path == "users/9/favorites/$kind/$id") {
                rows.remove(id)
            }
        }
        if (request.method == "POST" && path == "users/9/favorites/playlists") {
            playlists.add(uuid to "Theirs")
        }
        return MockResponse().setBody("{}")
    }

    fun song(id: Int) =
        """{"id":$id,"title":"Song $id","duration":100,"artist":{"id":1,"name":"Someone"}}"""

    /** A playlist that the listener made. */
    fun playlist(id: String, title: String) =
        """{"uuid":"$id","title":"$title","creator":{"id":9}}"""

    /** The row of a folder for a playlist. */
    fun playlistRow(id: String, title: String) =
        """{"itemType":"PLAYLIST","data":${playlist(id, title)}}"""

    /** The row of a folder for a folder. */
    fun folderRow(id: String, title: String) =
        """{"itemType":"FOLDER","name":"$title","data":{"id":"$id"}}"""

    /** A page of TIDAL with the modules [modules]. */
    fun page(vararg modules: String) =
        """{"title":"Page","rows":[${modules.joinToString(",") { """{"modules":[$it]}""" }}]}"""

    /** A row of [total] songs on a page, of which it shows the first [shown]. */
    fun trackList(shown: Int, total: Int, path: String = "pages/data/more") =
        """{"id":"songs","type":"TRACK_LIST","title":"Songs","pagedList":{"dataApiPath":"$path",
            "totalNumberOfItems":$total,"items":[${(1..shown).joinToString(",") { song(it) }}]}}"""
}
