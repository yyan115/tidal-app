package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.map.Mapper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Holds the app for a run of the Monkey: it signs the app in to the fake TIDAL, fills it, opens it
 * and waits, while the Monkey touches the app from outside. The fake lives in the process of the
 * app, which is the process of the test, so it is there as long as this test runs, and Android does
 * not end the process of a running test to free memory. A crash of the app ends the test too, and
 * the Monkey has the stack by then, because Android tells it first.
 *
 * The test reports what it sees at once and not at its end, as status lines of the runner, so that
 * the reports of a run that crashed are there. The lines start with "monkey." and are read by
 * scripts/monkey_holder.py: ready, page (every second), frozen, slowest, asked and restored.
 *
 * The runner argument monkey starts it, and scripts/monkey_holder.sh gives it. Without it the test
 * is skipped, so the checks of a pull request leave it out. The file monkey-over in the folder of
 * the app ends it.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MonkeyHolderTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val phone = OnlyThisPhone { host, by -> tell("asked", "$host by $by") }

    @get:Rule(order = -1)
    val tidal = FakeTidal()

    @get:Rule(order = 0)
    val queue = EmptyDownloadQueue()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val watch = AnswerWatch(Handler(Looper.getMainLooper())::post)
    private val shown = ShownWindows(app)
    private val over = File(app.filesDir, "monkey-over")

    private fun tell(what: String, text: String) =
        instrumentation.sendStatus(STATUS, Bundle().apply { putString("monkey.$what", text) })

    /** The activity of the app that is in front, or null. It is asked for on the main thread. */
    private fun activity(): MainActivity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()

    private fun MainActivity.model() = ViewModelProvider(this)[MainViewModel::class.java]

    /** Removes the files of the songs that the run downloaded, so that none stays on the device. */
    @After fun removeTheDownloads() {
        queue.clear()
        app.library.localTracks().filter { it.isDownload }
            .forEach { val _ = app.downloadFiles.delete(Uri.parse(it.localUri)) }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun theAppRunsWithTheFakeTidalWhileTheMonkeyTouchesIt() {
        assumeTrue(
            "The run of the Monkey belongs to the nightly run",
            InstrumentationRegistry.getArguments().getString("monkey") == "true"
        )
        assertFalse(
            "The touches of the Monkey can leave the app for the backdrop of the tests",
            "BackdropActivity" in ScreenOverride.shell("dumpsys activity activities")
        )
        check(phone.holds(app.http.proxySelector)) {
            "The client of the app was built before the rule that keeps its requests on the phone"
        }
        over.delete()
        val music = MadeUpTidal(tidal).apply { stock() }
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(app).components {
                add(Mapper<String, String> { address, _ -> music.coverOf(address) })
            }.build()
        )
        app.settings.update {
            it.copy(
                welcomeDone = true,
                setupShown = true,
                offline = false,
                downloadOnWifi = false,
                checkUpdates = false,
                scrobble = false
            )
        }
        putSongsOnTheDevice()
        open()
        tell("ready", "true")
        hold()
        tell("slowest", "${watch.slowestMs} ms")
    }

    /** Songs of the listener, a playlist of the phone and plays of the last days. */
    private fun putSongsOnTheDevice() {
        val songs = (1..8).map { number ->
            val asset = if (number % 2 == 0) "cover-a1.flac" else "cover-b.flac"
            val file = File(app.filesDir, "monkey-$number.flac")
            instrumentation.context.assets.open(asset).use { input ->
                file.outputStream().use(input::copyTo)
            }
            Track(
                "local:monkey-$number",
                "Song $number of the phone",
                "Artist ${number % 3}",
                "Album ${number % 2}",
                durationMs = 1_000,
                localUri = Uri.fromFile(file).toString(),
                quality = "FLAC"
            )
        }
        songs.forEach(app.library::save)
        val playlist = app.library.createPlaylist("Playlist of the phone")
        songs.take(5).forEach { app.library.addToPlaylist(playlist.id, it) }
        songs.forEachIndexed { index, song ->
            app.library.recordPlay(song, 60_000, System.currentTimeMillis() - index * DAY_MS)
        }
    }

    /**
     * Opens the app, waits for the library of the account, starts a song, so that the small player
     * is there from the first touch on, and queues downloads, of which some are done when the
     * touches begin and the others run while they come.
     */
    private fun open() {
        startTheScreen()
        waitFor("The library of the fake TIDAL was not loaded") {
            it.favorites.size >= 100 && it.albums.isNotEmpty() && it.playlists.isNotEmpty()
        }
        waitFor("The player gave no answer") { it.playback.known }
        val _ = onMain { model ->
            val songs = model.state.value.favorites
            model.play(songs.take(40), 0, "Monkey", shuffle = false)
            model.downloadAll(songs.drop(40))
        }
        waitFor("No song was loaded") { it.playback.track != null }
        waitFor("No download arrived") { state -> state.local.count { it.isDownload } >= 3 }
    }

    private fun waitFor(problem: String, met: (AppState) -> Boolean) {
        val end = System.currentTimeMillis() + START_MS
        while (!onMain { met(it.state.value) }) {
            check(System.currentTimeMillis() < end) { "$problem within ${START_MS / 1000} s" }
            Thread.sleep(200)
        }
    }

    /** Runs [use] on the main thread with the model of the screen. Without one it is false. */
    private fun onMain(use: (MainViewModel) -> Any): Boolean {
        var result: Any = false
        instrumentation.runOnMainSync { result = activity()?.model()?.let(use) ?: false }
        return result != false
    }

    /** Reports the page every second until the Monkey has ended, and fails when the app froze. */
    private fun hold() {
        val end = System.currentTimeMillis() + LONGEST_MS
        while (!over.exists()) {
            check(System.currentTimeMillis() < end) {
                "The Monkey did not end within ${LONGEST_MS / 60_000} minutes"
            }
            val page = watch.ask(::look)
            if (page == null) {
                val stack = Looper.getMainLooper().thread.stackTrace.joinToString("\n") {
                    "  at $it"
                }
                tell("frozen", "no answer for ${watch.limitMs} ms\n$stack")
                fail("The main thread gave no answer for ${watch.limitMs} ms\n$stack")
            } else {
                tell("page", page.getOrThrow())
            }
            Thread.sleep(SAMPLE_MS)
        }
    }

    private var away = 0
    private var signedOut = 0
    private var offline = 0

    /**
     * The name of the page. A touch can sign the listener out or turn the offline mode on, and then
     * no page of TIDAL opens any more. The run sees each of these states for half a minute, and
     * then the listener signs in again as the browser would, or the offline mode goes off.
     */
    private fun look(): String {
        val activity = activity()
        away = if (activity == null) away + 1 else 0
        if (away > AWAY_SAMPLES) openAgain()
        if (activity == null) return ShownPage.OUTSIDE
        val model = activity.model()
        val state = model.state.value
        signedOut = if (state.signedIn || state.signingIn) 0 else signedOut + 1
        offline = if (state.settings.offline) offline + 1 else 0
        if (signedOut > STATE_SAMPLES) {
            signedOut = 0
            val login = model.beginBrowserLogin()
            model.completeBrowserLogin("tidal://login/auth?code=again&state=${login.state}")
            tell("restored", "signed in again")
        }
        if (offline > STATE_SAMPLES) {
            offline = 0
            model.settings { it.copy(offline = false) }
            tell("restored", "offline mode turned off")
        }
        return shown.page(activity.window.decorView, state)
    }

    /**
     * Closes what is left of the screen and opens the app anew. The Monkey starts the app about
     * every five seconds, which brings it back from the home screen. On Android 16 a start at the
     * moment in which a video went into its small window while the screen turned left the app
     * without a window, and no later start brought it back, so the touches missed the app for the
     * rest of the run.
     */
    private fun openAgain() {
        away = 0
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        (Stage.entries - Stage.DESTROYED).flatMap(monitor::getActivitiesInStage)
            .filterIsInstance<MainActivity>().forEach(MainActivity::finishAndRemoveTask)
        startTheScreen()
        tell("restored", "app opened anew")
    }

    private fun startTheScreen() = app.startActivity(
        Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    private companion object {
        /** A code of a status that the runner itself does not use. */
        const val STATUS = 10
        const val START_MS = 90_000L
        const val SAMPLE_MS = 1_000L
        const val STATE_SAMPLES = 30
        const val AWAY_SAMPLES = 15
        const val DAY_MS = 86_400_000L

        /** Longer than the limit of the Monkey in the nightly run, which ends the run first. */
        const val LONGEST_MS = 90 * 60_000L
    }
}
