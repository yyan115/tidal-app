package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.RefreshPace
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.SignOutNote
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.QueueResumption
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.playback.SessionRequests
import io.github.yyan115.opentune.playback.WidgetState
import io.github.yyan115.opentune.ui.MainViewModel
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/**
 * What happens around the moment in which an account goes: a screen reads the library or opens,
 * a sign-in starts, the player holds no queue yet, or the app ends right after.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SignOutMomentsTest {
    private var app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val tidal = TwoListeners()
    private val main = shadowOf(Looper.getMainLooper())
    private val models = ViewModelStore()
    private var service: ServiceController<PlaybackService>? = null
    private val streamed = Track("230900", "Streamed", "Artist")

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        app.replaceTidal(tidal.client)
    }

    @After fun close() {
        models.clear()
        // The next test cannot release a player that is left over from this one.
        service?.destroy()
        app.replaceTidal(null)
    }

    private fun signIn(number: String) = onTheSide("the sign-in of $number") {
        tidal.signIn(number)
    }

    private fun model(): MainViewModel {
        val model = MainViewModel(app)
        models.put("model ${System.nanoTime()}", model)
        runUntil("the screen has read the library") {
            val state = model.state.value
            state.library.read && !state.syncing &&
                (!tidal.client.signedIn || state.albums.isNotEmpty())
        }
        return model
    }

    private fun finish(job: Job) = runUntil("the sign-out") { job.isCompleted }

    /** Lets every wait of the screens pass and runs what follows, with [look] after each step. */
    private fun rest(look: () -> Unit = {}) = repeat(100) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        Thread.sleep(1)
        while (!main.isIdle) {
            main.runOneTask()
            look()
        }
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun noScreenShowsWhatItReadBeforeTheAccountWent() {
        signIn("1")
        val model = model()
        fun shown() = model.state.value.favorites.any { it.id == streamed.id }
        // The sign-out starts after each step of the reading that a change of the library begins,
        // until the reading has no step left.
        var tasks = 0
        var reading = true
        while (reading) {
            app.library.setFavorite(streamed, true)
            runUntil("the heart is shown") { shown() }
            val before = app.account.gone
            // Earlier readings have had their rest, so this change is read right away.
            rest()
            val name = "File $tasks"
            app.library.save(Track("local:230901", name, "Artist", localUri = "file:///f.flac"))
            // The screen gathers changes for a moment before it reads.
            ShadowSystemClock.advanceBy(Duration.ofMillis(RefreshPace.GATHER_MS))
            fun read() = model.state.value.local.any { it.title == name }
            var ran = 0
            while (ran <= tasks && !read()) {
                awaitTask("a step of the reading")
                // The library is held while the task runs, so that no read ends before the task
                // that asked for it waits, and each read is a step on every computer.
                synchronized(app.library) { main.runOneTask() }
                ran++
            }
            reading = !read()
            val signOut = app.account.signOut(emptyList())
            var after = false
            runUntil("the sign-out of $tasks") {
                if (app.account.gone > before && shown()) after = true
                signOut.isCompleted
            }
            rest { if (shown()) after = true }
            assertFalse("The sign-out started after $tasks steps", after)
            signIn("1")
            tasks++
        }
        assertTrue("The reading has $tasks steps", tasks > 5)
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aSignInDuringASignOutWaitsForItsEnd() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = SecureSessionStore(app) { key }
        ReflectionHelpers.setField(app, "sessions\$delegate", lazyOf(store))
        signIn("1")
        val model = model()
        val signOut = app.account.signOut(emptyList())
        val login = model.beginBrowserLogin()
        model.completeBrowserLogin("tidal://login/auth?code=2&state=${login.state}")
        runUntil("the answer of the sign-in") {
            val state = model.state.value
            signOut.isCompleted && (state.signedIn || state.error != null)
        }
        assertEquals("The account that is signed in", "2", tidal.client.accountId)
        assertEquals(null, model.state.value.error)
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aScreenThatOpensWhileACutOffSignOutIsFinishedShowsNoSearches() {
        val searches = app.getSharedPreferences("search", Context.MODE_PRIVATE)
        var step = 0
        var over = false
        while (!over) {
            searches.edit().putString("recent", "[\"gift for anna\"]").commit()
            SignOutNote(app).write("1")
            val start = app.account.start()
            repeat(step) {
                awaitTask("the next step") { start.isCompleted }
                if (!main.isIdle) main.runOneTask()
            }
            over = start.isCompleted
            models.clear()
            val model = model()
            finish(start)
            assertEquals(
                "Opened after $step steps",
                emptyList<String>(),
                model.state.value.recentSearches
            )
            step++
        }
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aPlayerThatHasNotReadTheSavedQueueKeepsTheSongsOfThePhone() {
        val own = Track("local:230902", "File", "Artist", localUri = "file:///f.flac")
        app.library.save(own)
        signIn("1")
        startPlayer()
        val songs = listOf(streamed, own).map(JsonCodec::storeTrack)
        SavedQueueFiles(app).newQueue(
            QueueSnapshot(songs, listOf(false, true), 1, 5_000, false, 0)
        ).commit()
        finish(app.account.signOut(emptyList()))
        val saved = SavedQueueFiles(app).values()
        val queue = JsonCodec.decodeTracks(saved["queue"] as? String ?: "[]")
        assertEquals(listOf(own.id), queue.map(Track::id))
        assertEquals("The place in the song", 5_000L, saved["position"])
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aStartDoesNothingInTheNameOfAnAccountThatIsBeingSignedOut() {
        signIn("1")
        // A library that could not note who signed in, and a sign-out that was cut off.
        app.library.writableDatabase.delete("cloud_cache", "kind='listener'", null)
        SignOutNote(app).write("1")
        val start = app.account.start()
        val _ = model()
        finish(start)
        assertEquals("The account that is noted", null, app.library.listener())
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun theWidgetNamesTheSongOfThePhoneThatThePlayerKeeps() {
        val own = Track("local:230903", "Own song", "Artist", localUri = "file:///f.flac")
        app.library.save(own)
        signIn("1")
        startPlayer()
        val held = checkNotNull(PlaybackService.openSession).player
        held.setMediaItem(app.sources.unresolved(own))
        finish(app.account.signOut(emptyList()))
        assertEquals(own.title, WidgetState.read(app)?.title)
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aSavedQueueThatIsReadWhileTheAccountGoesIsReadAgain() {
        val phone = SlowQueue(app.baseContext)
        app = startedAgain(app, phone) { it.replaceTidal(tidal.client) }
        val own = Track("local:230904", "File", "Artist", localUri = "file:///f.flac")
        app.library.save(own)
        signIn("1")
        val songs = listOf(streamed, own).map(JsonCodec::storeTrack)
        SavedQueueFiles(app).newQueue(
            QueueSnapshot(songs, listOf(false, false), 0, 0, false, 0)
        ).commit()
        val player = ExoPlayer.Builder(app).build()
        phone.holdTheNextReading()
        val main = CoroutineScope(Dispatchers.Main)
        val restore = main.async { QueueResumption(app, player, main).restore() }
        runUntil("the queue is read") { phone.reading }
        finish(app.account.signOut(emptyList()))
        phone.goOn()
        runUntil("the answer") { restore.isCompleted }
        assertEquals(
            listOf(own.id),
            (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        )
        player.release()
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aPlayerThatHasNotReadTheQueueLeavesTheWidgetOfASongOfThePhone() {
        val own = Track("local:230905", "Own song", "Artist", localUri = "file:///f.flac")
        app.library.save(own)
        signIn("1")
        startPlayer()
        WidgetState.write(app, WidgetState.Snapshot(own.title, "Artist", false))
        finish(app.account.signOut(emptyList()))
        assertEquals(own.title, WidgetState.read(app)?.title)
    }

    /** The songs of the saved queue. */
    private fun savedSongs(): List<String> {
        val saved = SavedQueueFiles(app).values()["queue"] as? String ?: "[]"
        return JsonCodec.decodeTracks(saved).map(Track::id)
    }

    /**
     * Signs out while the player holds two songs of the account. It returns in the second in which
     * the last one still stands in the queue, without its name.
     */
    private fun signOutWithAQueue(): Job {
        signIn("1")
        startPlayer()
        val songs = listOf(streamed, Track("230906", "Next", "Artist"))
        checkNotNull(PlaybackService.openSession).player
            .setMediaItems(songs.map(app.sources::unresolved))
        runUntil("the queue is saved") { savedSongs() == songs.map(Track::id) }
        assertEquals("Before the sign-out", streamed.title, WidgetState.read(app)?.title)
        val before = app.account.gone
        val signOut = app.account.signOut(emptyList())
        runUntil("the account has gone") { app.account.gone > before }
        main.idle()
        return signOut
    }

    @Test fun aPlayerThatEndsRightAfterTheSignOutKeepsNoSongOfTheAccount() {
        val ends = mapOf<String, (ServiceController<PlaybackService>) -> Unit>(
            "ended" to {},
            "swiped away" to { it.get().onTaskRemoved(null) }
        )
        for ((how, end) in ends) {
            val signOut = signOutWithAQueue()
            val player = checkNotNull(service)
            end(player)
            player.destroy()
            service = null
            finish(signOut)
            assertEquals(
                "The saved queue of a player that was $how",
                emptyList<String>(),
                savedSongs()
            )
        }
    }

    @Test fun theWidgetNamesNoSongFromTheSignOutOn() {
        val signOut = signOutWithAQueue()
        assertEquals("Right after the sign-out", null, WidgetState.read(app)?.title)
        finish(signOut)
        assertEquals("After its end", null, WidgetState.read(app)?.title)
        assertEquals(emptyList<String>(), savedSongs())
    }

    private fun startPlayer() {
        val started = Robolectric.buildService(PlaybackService::class.java).create()
        service = started
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            started.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        )
    }

    // Fixes: Song of a TIDAL account put into the queue by a car during the sign-out
    @Test fun aSignOutIsOverOnlyAfterTheRequestsOfControllersHaveEnded() {
        signIn("1")
        startPlayer()
        val requests = ReflectionHelpers.getField<Lazy<SessionRequests>>(
            checkNotNull(service).get(),
            "requests\$delegate"
        ).value
        // The request of a car that cannot be interrupted, such as one that waits for an answer.
        val answer = CompletableDeferred<Unit>()
        val _ = requests.later("held") { withContext(NonCancellable) { answer.await() } }
        shadowOf(Looper.getMainLooper()).idle()
        val signOut = app.account.signOut(emptyList())
        rest()
        assertFalse("Over while the request still runs", signOut.isCompleted)
        answer.complete(Unit)
        finish(signOut)
    }

    @Test fun whatTidalSaidAboutAStreamedSongGoesWithTheAccount() {
        val download = Track("230904", "Download", "Artist", localUri = "file:///d.flac")
        app.library.saveDownload(download, "key")
        signIn("1")
        val stream = StreamInfo(
            uri = "https://audio.tidal.invalid/1",
            mimeType = "audio/flac",
            codec = "flac",
            quality = "LOSSLESS",
            trackGain = -7.0
        )
        for (song in listOf(streamed, download)) {
            val _ = app.sources.item(song, stream)
        }
        finish(app.account.signOut(emptyList()))
        fun kept(song: Track) =
            listOf(app.sources.quality(song.id) != null, app.sources.gains(song.id) != null)
        assertEquals("Of the streamed song", listOf(false, false), kept(streamed))
        assertEquals("Of the download", listOf(true, true), kept(download))
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aSignOutStaysDoneWhenTheAppIsEndedRightAfterIt() {
        val phone = UnwrittenPhone(app.baseContext)
        app = startedAgain(app, phone) { it.replaceTidal(tidal.client) }
        signIn("1")
        val searches = app.getSharedPreferences("search", Context.MODE_PRIVATE)
        searches.edit().putString("recent", "[\"gift for anna\"]").commit()
        val queue = app.getSharedPreferences("playback", Context.MODE_PRIVATE)
        queue.edit().putString("queue", JsonCodec.encodeTracks(listOf(streamed))).commit()
        finish(app.account.signOut(emptyList()))
        phone.loseWhatWasNotWritten()
        assertEquals("The searches", null, searches.getString("recent", null))
        assertEquals("The queue", null, queue.getString("queue", null))
    }
}

/**
 * A phone on which one reading of the saved queue takes long: it has what the queue holds at its
 * start, and it gives it only when [goOn] is called.
 */
private class SlowQueue(phone: Context) : ContextWrapper(phone) {
    private val hold = AtomicBoolean()
    private val release = CountDownLatch(1)

    @Volatile var reading = false
        private set

    fun holdTheNextReading() = hold.set(true)

    fun goOn() = release.countDown()

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val real = super.getSharedPreferences(name, mode)
        if (name != "playback") return real
        return object : SharedPreferences by real {
            override fun getAll(): MutableMap<String, *> {
                val held = HashMap(real.all)
                if (hold.compareAndSet(true, false)) {
                    reading = true
                    check(release.await(20, TimeUnit.SECONDS)) { "The reading was not let go." }
                }
                return held
            }
        }
    }
}

/**
 * A phone whose app Android ends before it has written what it only applied. A change that was
 * committed is on the disk, and a later commit takes the applied ones with it.
 */
private class UnwrittenPhone(phone: Context) : ContextWrapper(phone) {
    private val files = mutableMapOf<String, Unwritten>()

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        files.getOrPut(name) { Unwritten(super.getSharedPreferences(name, mode)) }

    fun loseWhatWasNotWritten() = files.values.forEach(Unwritten::lose)
}

private class Unwritten(private val real: SharedPreferences) : SharedPreferences by real {
    private var written: Map<String, Any?> = real.all.toMap()

    override fun edit(): SharedPreferences.Editor = Watched(real.edit())

    fun lose() {
        val editor = real.edit().clear()
        for ((key, value) in written) {
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.map { it.toString() }.toSet())
            }
        }
        check(editor.commit())
    }

    private inner class Watched(private val editor: SharedPreferences.Editor) :
        SharedPreferences.Editor by editor {
        override fun putString(key: String?, value: String?) = also { editor.putString(key, value) }

        override fun putStringSet(key: String?, values: MutableSet<String>?) =
            also { editor.putStringSet(key, values) }

        override fun putInt(key: String?, value: Int) = also { editor.putInt(key, value) }

        override fun putLong(key: String?, value: Long) = also { editor.putLong(key, value) }

        override fun putFloat(key: String?, value: Float) = also { editor.putFloat(key, value) }

        override fun putBoolean(key: String?, value: Boolean) =
            also { editor.putBoolean(key, value) }

        override fun remove(key: String?) = also { editor.remove(key) }

        override fun clear() = also { editor.clear() }

        override fun commit(): Boolean = editor.commit().also {
            if (it) written = real.all.toMap()
        }
    }
}
