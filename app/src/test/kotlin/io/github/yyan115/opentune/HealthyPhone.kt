package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.AccountData
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.time.Duration
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * The app with its model and without its player, on a [HealthyTidal]. It can be started over on an
 * empty phone, and it can end as Android ends it.
 */
@UnstableApi
internal class HealthyPhone {
    private val key = KeyGenerator.getInstance("AES").generateKey()

    private fun withKey(app: OpenTuneApp) = app.also {
        val sessions = SecureSessionStore(it) { key }
        ReflectionHelpers.setField(it, "sessions\$delegate", lazyOf(sessions))
    }

    var app: OpenTuneApp = withKey(ApplicationProvider.getApplicationContext())
        private set
    val tidal = HealthyTidal(app.sessions)
    private val base: Context = app.baseContext
    private var store = ViewModelStore()
    val model: MainViewModel
        get() = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[
            MainViewModel::class.java
        ]

    /** The work that was asked for and has not come to its end. */
    val jobs = mutableListOf<Job>()

    private val taskThread = Executors.newSingleThreadExecutor {
        Thread(it, "kept jobs").apply { isDaemon = true }
    }

    fun open() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        forgetWorkManager()
        val jobs = Configuration.Builder().setExecutor { }.setTaskExecutor(taskThread).build()
        WorkManager.initialize(app, jobs)
        app.replaceTidal(tidal.client)
    }

    fun close() {
        tidal.release()
        end()
        forgetWorkManager()
        taskThread.shutdown()
    }

    private fun forgetWorkManager() = listOf("sDelegatedInstance", "sDefaultInstance").forEach {
        WorkManagerImpl::class.java.getDeclaredField(it).apply { isAccessible = true }
            .set(null, null)
    }

    /** Ends the app without a word to it. */
    private fun end() {
        cancel(AccountData::class.java, app.account)
        cancel(Downloads::class.java, app.downloads)
        app.background.cancel()
        store.clear()
        app.replaceTidal(null)
        app.library.close()
        jobs.clear()
    }

    private fun cancel(type: Class<*>, owner: Any) = (
        type.getDeclaredField("scope").apply { isAccessible = true }.get(owner) as CoroutineScope
        ).cancel()

    /** Ends the app and starts it again, with [meanwhile] in between. */
    fun startAgain(meanwhile: () -> Unit = {}) {
        end()
        forgetReadPreferences()
        meanwhile()
        val next = OpenTuneApp()
        val itself = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = next
        }
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }.invoke(next, itself)
        app = withKey(next)
        tidal.startAgain(app.sessions)
        app.replaceTidal(tidal.client)
        app.onCreate()
        store = ViewModelStore()
    }

    /** A phone on which the app was never used. */
    fun startOver() {
        tidal.startOver()
        startAgain {
            File(app.dataDir, "shared_prefs").listFiles().orEmpty().forEach { it.delete() }
            DamagedLibraries.remove(app.getDatabasePath("library.db"))
            val _ = File(app.filesDir, "debug/events.log").delete()
        }
        rest()
    }

    fun turn() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TURN_MS))
        Thread.sleep(1)
    }

    /** Lets the waits pass that gather changes and that pace the readings of the lists. */
    private fun passTheWaits() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(WAITS))
    }

    /** Runs the app until nothing is asked of it any more. No answer may be held. */
    fun rest() {
        calm()
        passTheWaits()
        calm()
        jobs.clear()
    }

    private fun calm() {
        var calm = 0
        var seen = -1
        val end = System.nanoTime() + LIMIT * SECOND
        while (calm < CALM) {
            turn()
            // A request that waits for its thread has not reached TIDAL, and it has once the
            // threads of the app are free. That is awaited, and everything is looked at again.
            fun still() = tidal.arrived.get() == seen && tidal.quiet &&
                jobs.all { it.isCompleted } &&
                model.state.value.let { it.library.read && !it.syncing } && showsThePhone()
            val done = still() && AppThreads.awaitFree() && still()
            seen = tidal.arrived.get()
            calm = if (done) calm + 1 else 0
            if (System.nanoTime() >=
                end
            ) {
                outOfTime(LIMIT.toInt(), "the app comes to rest, " + why())
            }
        }
    }

    /** Runs the app until no further request arrives, while answers are held. */
    fun settle() {
        passTheWaits()
        var calm = 0
        var seen = -1
        val end = System.nanoTime() + LIMIT * SECOND
        while (calm < CALM_HELD) {
            turn()
            val now = tidal.arrived.get()
            calm = if (now == seen && tidal.quiet && showsThePhone()) calm + 1 else 0
            seen = now
            if (System.nanoTime() >=
                end
            ) {
                outOfTime(LIMIT.toInt(), "no further request arrives, " + why())
            }
        }
    }

    private fun why() =
        "quiet=${tidal.quiet} ${tidal.waiting()} jobs=${jobs.count { !it.isCompleted }} " +
            "syncing=${model.state.value.syncing} read=${model.state.value.library.read} " +
            "shown=${model.state.value.localPlaylists.map { it.title to it.trackIds }} " +
            "library=${app.library.playlists()
                .map { it.title to it.trackIds }} " +
            "files=${model.state.value.favorites.filter(Track::isFile).map(Track::id)} " +
            "saved=${app.library.favorites().filter(Track::isFile).map(Track::id)}"

    /**
     * Whether the screens show the files, the saved songs and the playlists of the phone as the
     * library has them.
     */
    private fun showsThePhone(): Boolean {
        val shown = model.state.value
        val marked = app.library.favorites()
        val saved = shown.favorites.mapTo(HashSet(), Track::id)
        // A song whose removal waits for TIDAL is not shown, whatever its mark says.
        val removing = app.library.pendingFavorites(app.tidal.accountId).filterValues { !it }.keys
        val files = marked.filter(Track::isFile).map(Track::id).toSet()
        return saved.containsAll(marked.map(Track::id) - removing) &&
            shown.favorites.filter(Track::isFile).map(Track::id).toSet() == files &&
            shown.localPlaylists.map { it.id to (it.title to it.trackIds) }.toMap() ==
            app.library.playlists().associate { it.id to (it.title to it.trackIds) }
    }

    /** Runs the app until [holds]. */
    fun until(what: String, holds: () -> Boolean) {
        val end = System.nanoTime() + LIMIT * SECOND
        while (!holds()) {
            turn()
            if (System.nanoTime() >= end) outOfTime(LIMIT.toInt(), what)
        }
    }

    /** Runs the app until [job] has come to its end. It needs no answer of TIDAL. */
    fun finish(job: Job) {
        val end = System.nanoTime() + LIMIT * SECOND
        while (!job.isCompleted) {
            turn()
            if (System.nanoTime() >= end) outOfTime(LIMIT.toInt(), "a change on the phone")
        }
    }

    /** Runs [work] off the main thread while the app goes on. */
    fun <T> aside(work: suspend () -> T): T {
        val job = CoroutineScope(Dispatchers.IO).async { work() }
        val end = System.nanoTime() + LIMIT * SECOND
        while (!job.isCompleted) {
            turn()
            if (System.nanoTime() >= end) outOfTime(LIMIT.toInt(), "work aside")
        }
        return runBlocking { job.await() }
    }

    private companion object {
        const val TURN_MS = 50L
        const val WAITS = 8L
        const val CALM = 3
        const val CALM_HELD = 6
        const val LIMIT = 30L
        const val SECOND = 1_000_000_000L
    }
}
