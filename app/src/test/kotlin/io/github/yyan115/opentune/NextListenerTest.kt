package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.SystemClock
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
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRequests
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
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
import org.robolectric.shadows.ShadowSystemClock

/**
 * The listener with the account 1 signs out, and the one with the account 2 signs in on the same
 * phone, with the app open all the time. The second one gets nothing of the first.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class NextListenerTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val tidal = TwoListeners()
    private val models = ViewModelStore()
    private lateinit var model: MainViewModel
    private lateinit var pages: PagesViewModel

    private val routes = listOf(
        PageRoute.ForYou,
        PageRoute.Home,
        PageRoute.Explore,
        PageRoute.Mixes,
        PageRoute.artist("5")
    )

    @Before fun theFirstListenerSignsIn() {
        // Each run gets a WorkManager of its own. The one of the app is there once in a process.
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        // The playback service does not run here, and the app takes that as a player that is not
        // reachable.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        app.replaceTidal(tidal.client)
        signIn("1")
        val provider = ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))
        model = provider[MainViewModel::class.java]
        pages = provider[PagesViewModel::class.java]
        until("the library of the first listener") {
            model.state.value.albums.map { it.title } == listOf("Album of 1") &&
                !model.state.value.syncing
        }
    }

    @After fun close() {
        tidal.held = ""
        models.clear()
        app.replaceTidal(null)
    }

    /**
     * Called after every task of the main thread. A screen draws in such a task, so this sees all
     * that the listener can see, also what is there for a moment only.
     */
    private var look = {}

    /** Runs the main thread until [condition] holds. */
    private fun until(what: String, seconds: Int = 10, condition: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!condition()) {
            assertTrue("After $seconds s: $what", System.nanoTime() < end)
            ShadowSystemClock.advanceBy(Duration.ofMillis(5))
            while (!main.isIdle) {
                main.runOneTask()
                look()
            }
            Thread.sleep(2)
        }
    }

    /** Signs in while the main thread runs. A sign-in can wait for the end of a sign-out. */
    private fun signIn(number: String) {
        val signIn = CoroutineScope(Dispatchers.IO).async { tidal.signIn(number) }
        until("the sign-in of $number") { signIn.isCompleted }
        runBlocking { signIn.await() }
    }

    private fun signOut() {
        model.signOut()
        until("the sign-out") { !tidal.client.signedIn && !model.state.value.signedIn }
    }

    /** The titles of the pages that the app holds, or null for a page without its content. */
    private fun titles() = pages.state.value.values.map { it.page?.title }

    private fun load() = routes.forEach { pages.load(it) }

    // Fixes: Home of the previous TIDAL account shown to the next one
    @Test fun theNextListenerSeesNoPageOfTheFirst() {
        load()
        until("the pages of the first listener") { titles() == routes.map { "Page of 1" } }
        signOut()
        assertEquals("No page is left", emptyList<String?>(), titles())
        val seen = mutableSetOf<String?>()
        look = { seen += titles() }
        // On a busy machine every answer can be there before the call that asks for the pages is
        // over. TIDAL answers later here, so the test sees what the app shows until then.
        tidal.held = "/pages/"
        signIn("2")
        load()
        look()
        // The app asks TIDAL after it has shown what it keeps of a page.
        until("the requests of the next listener") {
            tidal.log.count { it.startsWith("2 ") && "/pages/" in it } == routes.size
        }
        assertEquals("While the pages load", setOf<String?>(null), seen)
        tidal.held = ""
        until("the pages of the next listener") { titles() == routes.map { "Page of 2" } }
        assertEquals("Until the pages are there", setOf(null, "Page of 2"), seen)
    }

    // Fixes: Home loading without end after a sign-out while it loads
    // Fixes the kind (table): Home loading without end after a sign-out while it loads
    @Test fun aPageThatLoadedDuringTheSignOutLoadsForTheNextListener() {
        tidal.held = "/pages/"
        load()
        until("the requests for the pages") {
            tidal.log.count { "/pages/" in it } == routes.size
        }
        signOut()
        tidal.held = ""
        signIn("2")
        load()
        until("the pages of the next listener") { titles() == routes.map { "Page of 2" } }
    }

    // Fixes: Searches of the previous TIDAL account shown to the next one
    // Fixes the kind (table): Searches of the previous TIDAL account shown to the next one
    @Test fun theNextListenerSeesNoSearchOfTheFirst() {
        model.search("gift for anna")
        model.rememberSearch("gift for anna")
        signOut()
        val state = model.state.value
        assertEquals("The text of the search field", "", state.searchQuery)
        assertEquals("The recent searches", emptyList<String>(), state.recentSearches)
        val stored = app.getSharedPreferences("search", Context.MODE_PRIVATE)
        until("the stored searches are removed") { stored.all.isEmpty() }
    }

    /** Runs the main thread for [ms] of its clock and gives the texts that the search field had. */
    private fun textsOfTheSearch(ms: Long): Set<String> {
        val seen = mutableSetOf(model.state.value.searchQuery)
        look = { seen += model.state.value.searchQuery }
        val end = SystemClock.uptimeMillis() + ms
        until("$ms ms have passed") { SystemClock.uptimeMillis() >= end }
        look = {}
        return seen
    }

    /** The search waits until the text rests, and the next listener can sign in before that. */
    @Test fun noTextOfTheFirstListenerComesBackIntoTheSearchField() {
        model.search("gift for anna")
        until("the first search") { tidal.log.any { it.startsWith("1 ") && "search" in it } }
        signOut()
        assertEquals("After the sign-out", setOf(""), textsOfTheSearch(100))
        signIn("2")
        assertEquals("After the sign-in", setOf(""), textsOfTheSearch(1_000))
        val asked = tidal.log.filter { it.startsWith("2 ") && "search" in it }
        assertEquals("The searches of the next listener", emptyList<String>(), asked)
    }

    // Fixes: Search text jumping back to an earlier one while typing
    // Fixes the kind (table): Search text jumping back to an earlier one while typing
    @Test fun theTextInTheSearchFieldStaysWhateverChangesWhileTheSearchWaits() {
        val changes = mapOf(
            "offline mode goes on" to { app.settings.update { it.copy(offline = true) } },
            "offline mode goes off" to { app.settings.update { it.copy(offline = false) } },
            "the search is tried again" to { model.retrySearch() }
        )
        for ((name, change) in changes) {
            model.search("gift")
            assertEquals(name, setOf("gift"), textsOfTheSearch(500))
            model.search("gift for anna")
            change()
            assertEquals(name, setOf("gift for anna"), textsOfTheSearch(1_000))
        }
    }

    // Fixes: Failed downloads of the previous TIDAL account kept for the next
    // Fixes the kind (table): Failed downloads of the previous TIDAL account kept for the next
    @Test fun noDownloadOfTheFirstListenerIsLeftInTheQueue() {
        val songs = (1..3).map { Track("23010$it", "Queued $it", "Artist") }
        val _ = app.downloads.list.add(
            listOf(
                Download(songs[0]),
                Download(songs[1], failed = true, error = "storage"),
                Download(songs[2], failed = true, error = "gone")
            )
        )
        signOut()
        until("the queue is empty") { app.downloads.list.rows(0, 10).isEmpty() }
    }

    @Test fun aSongThatCountsAsPlayedDuringTheSignOutIsNotDownloaded() {
        app.settings.update { it.copy(offline = false).withDownloadPlayed(true) }
        // The account is there when the app asks for it, and gone when the song is in the queue.
        val session = Session("token-1", "r", Long.MAX_VALUE, "1", "US")
        val left = AtomicInteger(2)
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("", "") },
                object : SessionStore {
                    override fun read() = session.takeIf { left.getAndDecrement() > 0 }
                    override fun write(session: Session) = Unit
                    override fun clear() = Unit
                }
            )
        )
        DownloadRequests.afterPlay(app, Track("230501", "Played", "Artist"))
        assertTrue("The account was asked for", left.get() <= 0)
        assertEquals(emptyList<Download>(), app.downloads.list.rows(0, 10))
    }

    // Fixes: Queue of the previous TIDAL account still there after a sign-out
    @Test fun theNameOfTheListThatPlaysAndTheSavedQueueGoWithTheAccount() {
        val song = Track("230201", "Streamed", "Artist")
        val saved = app.getSharedPreferences("playback", Context.MODE_PRIVATE)
        model.play(listOf(song), source = "Songs for Anna")
        assertEquals("Songs for Anna", model.state.value.playback.source)
        // The player is not there in this test, so nobody takes the song out of the saved queue.
        saved.edit().putString("queue", JsonCodec.encodeTracks(listOf(song))).apply()
        signOut()
        assertEquals("", model.state.value.playback.source)
        assertEquals("The saved name", null, saved.getString("source", null))
        assertEquals("The saved queue", null, saved.getString("queue", null))
    }

    // Fixes: Songs saved by the previous TIDAL account shown as saved for the next
    // Fixes the kind (table): Songs saved by the previous TIDAL account shown as saved for the next
    @Test fun noSongOfTheFirstListenerIsMarkedAsSavedForTheNext() {
        val streamed = Track("230301", "Streamed", "Artist")
        val downloaded = Track("230302", "Downloaded", "Artist", localUri = "file:///d.flac")
        val file = Track("local:230303", "File", "Artist", localUri = "file:///f.flac")
        for (song in listOf(streamed, downloaded, file)) app.library.setFavorite(song, true)
        fun saved() = app.library.favorites().map(Track::id).toSet()
        signOut()
        until("the mark on the song that needs the account is gone") {
            saved() == setOf(downloaded.id, file.id)
        }
        signIn("1")
        assertEquals("The same listener", setOf(downloaded.id, file.id), saved())
        signOut()
        signIn("2")
        assertEquals("Another listener", setOf(file.id), saved())
    }

    @Test fun anotherListenerFindsNothingAlsoAfterASessionThatWasLost() {
        load()
        until("the pages of the first listener") { titles() == routes.map { "Page of 1" } }
        model.rememberSearch("gift for anna")
        val _ = app.downloads.list.add(
            listOf(Download(Track("230601", "Failed", "Artist"), failed = true, error = "gone"))
        )
        tidal.loseSession()
        signIn("2")
        assertEquals(emptyList<String?>(), titles())
        assertEquals(emptyList<String>(), model.state.value.recentSearches)
        assertEquals(emptyList<Download>(), app.downloads.list.rows(0, 10))
        assertEquals("The answers of the first", null, app.library.cache("1", "albums"))
        assertEquals("The next listener is signed in", "2", tidal.client.accountId)
    }

    // Fixes: Plays sent to the ListenBrainz account of the previous listener
    // Fixes the kind (table): Plays sent to the ListenBrainz account of the previous listener
    @Test fun thePlaysOfTheNextListenerDoNotGoToTheProfileOfTheFirst() {
        val server = "https://listens.invalid"
        app.settings.update { it.copy(scrobble = true, scrobbleServer = server) }
        app.library.queueScrobble(1, "{}")
        val off = Triple(false, Settings().scrobbleServer, 0)
        // Whoever signs in next, with the switch, the server and the number of waiting listens.
        val signIns = listOf(
            "1" to Triple(true, server, 1),
            "2" to off,
            "1" to off
        )
        for ((account, login) in signIns) {
            signOut()
            signIn(account)
            val settings = app.settings.state.value
            val waiting = app.library.pendingScrobbles().size
            val found = Triple(settings.scrobble, settings.scrobbleServer, waiting)
            assertEquals("The account $account signed in", login, found)
        }
    }
}

/**
 * A stand-in for TIDAL with an account for each number, for the unit tests. It answers inside the
 * HTTP client, so that it needs no server. Everything that it sends for an account names the
 * number of that account, and the token of a request says which account it is.
 */
private class TwoListeners : Interceptor {
    /** The requests that arrived, each as the number of its account and its path. */
    val log = CopyOnWriteArrayList<String>()

    /** The requests whose path holds this text wait for their answer until it is empty. */
    @Volatile var held = ""

    private val sessions = object : SessionStore {
        @Volatile private var session: Session? = null
        override fun read() = session
        override fun write(session: Session) {
            this.session = session
        }
        override fun clear() {
            session = null
        }
    }

    val client = TidalClient(
        { ClientIdentity("test-client", "test-secret") },
        sessions,
        OkHttpClient.Builder().addInterceptor(this).build(),
        apiBase = "https://tidal.invalid/v1/",
        authBase = "https://tidal.invalid/oauth/",
        apiBaseV2 = "https://tidal.invalid/v2/"
    )

    /** Signs in with the account [number], the way the browser hands the answer to the app. */
    suspend fun signIn(number: String) {
        val login = client.beginPkce()
        client.completePkce(login, "tidal://login/auth?code=$number&state=${login.state}")
    }

    /** Loses the session without a sign-out, as a phone does whose keystore lost the key. */
    fun loseSession() = sessions.clear()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        val number = request.header("Authorization")?.removePrefix("Bearer token-").orEmpty()
        log += "$number $path"
        while (held.isNotEmpty() && held in path) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            Thread.sleep(5)
        }
        val body = when {
            path.startsWith("/oauth/") -> {
                val form = request.body as FormBody
                val code = (0 until form.size).first { form.name(it) == "code" }.let(form::value)
                """{"access_token":"token-$code","refresh_token":"r","expires_in":3600}"""
            }

            path.endsWith("/sessions") -> """{"userId":$number,"countryCode":"US"}"""

            "/pages/" in path -> """{"id":"page","title":"Page of $number","rows":[]}"""

            path.endsWith(
                "favorites/tracks"
            ) -> list("""{"id":${number}01,"title":"Song of $number"}""")

            path.endsWith(
                "favorites/albums"
            ) -> list("""{"id":${number}02,"title":"Album of $number"}""")

            else -> """{"items":[],"totalNumberOfItems":0}"""
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
            .message("OK").body(body.toResponseBody(null)).build()
    }

    private fun list(item: String) = """{"items":[{"item":$item}],"totalNumberOfItems":1}"""
}
