package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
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
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRequests
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.playback.QueueResumption
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
            if (System.nanoTime() >= end) outOfTime(seconds, what)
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
        val before = app.account.forgotten.value
        model.signOut()
        until("the sign-out") { app.account.forgotten.value > before }
        assertEquals("Signed in", false, tidal.client.signedIn || model.state.value.signedIn)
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
        // A file of the listener enters the library through the importer before it can be saved.
        app.library.save(file)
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

    /**
     * What there is of a listener: the searches, the queue, scrobbling, its waiting listens and
     * the queue of downloads.
     */
    private fun left() = listOf(
        model.state.value.recentSearches.isNotEmpty(),
        savedQueue().contains("queue"),
        app.settings.state.value.scrobble,
        app.library.pendingScrobbles().isNotEmpty(),
        app.downloads.list.rows(0, 10).isNotEmpty()
    )

    private fun savedQueue() = app.getSharedPreferences("playback", Context.MODE_PRIVATE)

    private fun leaveSomething() {
        model.rememberSearch("gift for anna")
        savedQueue().edit().putString("queue", JsonCodec.encodeTracks(listOf(streamed))).apply()
        app.settings.update { it.copy(scrobble = true) }
        app.library.queueScrobble(1, "{}")
        val _ = app.downloads.list.add(listOf(Download(streamed, failed = true, error = "gone")))
    }

    // Fixes: Queue of a TIDAL account back after the app was closed during the sign-out
    // Fixes the kind (table): Queue of a TIDAL account back after the app was closed during the sign-out
    @Test fun theSavedQueueGoesAlsoWhenTheAppIsClosedDuringTheSignOut() {
        for (tasks in 0..4) {
            leaveSomething()
            val before = app.account.forgotten.value
            model.signOut()
            repeat(tasks) { shadowOf(Looper.getMainLooper()).runOneTask() }
            models.clear()
            until("the sign-out") { app.account.forgotten.value > before }
            assertEquals("Closed after $tasks", null, savedQueue().getString("queue", null))
            signIn("1")
            model = ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[
                MainViewModel::class.java
            ]
        }
    }

    /** A headset or the start of the screen can ask for the saved queue in the same moment. */
    @Test fun noSavedQueueComesBackWhileTheAccountGoes() {
        val player = ExoPlayer.Builder(app).build()
        leaveSomething()
        model.signOut()
        val main = CoroutineScope(Dispatchers.Main)
        val back = main.async { QueueResumption(app, player, main).restore() }
        until("the answer") { back.isCompleted }
        assertEquals("Songs in the player", 0, player.mediaItemCount)
        player.release()
    }

    private fun inTheFolderOfTheApp(name: String) =
        File(File(app.filesDir, "downloads").apply { mkdirs() }, name)

    /** Takes everything out that names an earlier listener, as in an app that is new. */
    private fun nobodyWasHere() {
        app.library.clearFavorites(app.library.favorites().map(Track::id))
        val tables =
            listOf("cloud_cache", "pending_favorites", "download_files", "download_queue", "tracks")
        for (table in tables) app.library.writableDatabase.delete(table, null, null)
        // The entries are read after every line that was asked for is written.
        val _ = app.debugLog.entries()
        File(app.filesDir, "debug/events.log").delete()
        app.settings.update { it.copy(setupPending = false, setupShown = false) }
    }

    // Fixes: Searches, queue and ListenBrainz uploads of a TIDAL account passed on to the next one after a sign-out in 0.8.5
    // Fixes the kind (table): Searches, queue and ListenBrainz uploads of a TIDAL account passed on to the next one after a sign-out in 0.8.5
    @Test fun whoeverSignedOutInAnEarlierVersionIsForgottenAtTheNextSignIn() {
        signOut()
        val file = "file:///d.flac"
        // What an earlier version can leave. None of it says which account it was.
        val signs = mapOf(
            "a download" to {
                val other = Track("230702", "Downloaded", "Artist", localUri = file)
                app.library.saveDownload(other, "key")
            },
            "a heart on its way to TIDAL" to { app.library.queueFavorite("7", "230701", true) },
            // It outlives a sign-out, so it does not say who was signed in last.
            "a heart of the new listener on its way" to
                {
                    val other = Track("230706", "Downloaded", "Artist", localUri = file)
                    app.library.saveDownload(other, "key")
                    app.library.queueFavorite("2", "230701", true)
                },
            "a list of an account" to {
                app.library.cache("7", "albums", "[]")
                app.library.cache("8", "albums", "[]")
            },
            "lyrics" to { app.library.cache("shared", "lyrics:230701", "") },
            "a download of version 0.7.0, as segments" to {
                val kept = "opentune-offline:230707"
                app.library.save(Track("230707", "Downloaded", "Artist", localUri = kept))
                app.sources.offlineFile("230707").writeText("{}")
            },
            "a download of version 0.6.4, as one file" to {
                val audio = inTheFolderOfTheApp("230708.flac").apply { writeText("audio") }
                val kept = Uri.fromFile(audio).toString()
                app.library.save(Track("230708", "Downloaded", "Artist", localUri = kept))
            },
            "a sign-out in the log" to
                { app.debugLog.add(DebugLog.Category.APP, DebugLog.SIGNED_OUT) }
        )
        for ((name, leave) in signs) {
            nobodyWasHere()
            leaveSomething()
            leave()
            signIn("2")
            // The login and its listens wait, switched off.
            assertEquals(name, listOf(false, false, false, true, false), left())
            assertEquals(name, "2", app.library.listener())
            signOut()
        }
    }

    @Test fun whoeverNeverSignedInKeepsEverythingAtTheFirstSignIn() {
        signOut()
        nobodyWasHere()
        model.rememberSearch("gift for anna")
        savedQueue().edit().putString("queue", JsonCodec.encodeTracks(listOf(streamed))).apply()
        app.settings.update { it.copy(scrobble = true, setupPending = true, setupShown = true) }
        app.library.queueScrobble(1, "{}")
        // A backup brings plays and playlists of the device with songs of TIDAL, and one of
        // them can get a heart without an account.
        app.library.recordPlay(streamed, 60_000)
        app.library.addToPlaylist(app.library.createPlaylist("Mine").id, streamed)
        app.library.setFavorite(streamed, true)
        // Version 0.8.5 and earlier restored the address of a download of another phone as well,
        // of a file or of the segments of version 0.7.0.
        val card = "content://documents/tree/1A2B-3C4D%3AMusic/document/1A2B-3C4D%3Aa.flac"
        val gone = Uri.fromFile(inTheFolderOfTheApp("230705.flac")).toString()
        for ((number, address) in listOf(card, "opentune-offline:230704", gone).withIndex()) {
            val restored = Track("23070${3 + number}", "Restored", "Artist", localUri = address)
            app.library.recordPlay(restored, 60_000)
        }
        signIn("2")
        assertEquals(listOf(true, true, true, true, false), left())
        assertEquals("The heart", true, app.library.isFavorite(streamed.id))
    }

    @Test fun theListenerWhoIsSignedInDuringTheUpdateKeepsEverything() {
        nobodyWasHere()
        leaveSomething()
        app.library.saveDownload(streamed.copy(localUri = "file:///d.flac"), "key")
        models.clear()
        model = ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[
            MainViewModel::class.java
        ]
        until("the account is kept") { app.library.listener() == "1" }
        assertEquals(listOf(true, true, true, true, true), left())
    }

    private companion object {
        val streamed = Track("230700", "Streamed", "Artist")
    }
}
