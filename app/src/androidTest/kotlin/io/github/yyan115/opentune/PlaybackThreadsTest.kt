package io.github.yyan115.opentune

import android.content.ComponentName
import android.net.Uri
import android.os.StrictMode
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The library holds its lock during a long write, such as the removal of a big folder or a restore,
 * and a call of the library that waits for it freezes the thread that made it. The main thread of
 * the app must never make such a call, so the playback service never does. StrictMode reports every
 * access to the database from the main thread, with the stack of the call.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackThreadsTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private lateinit var player: MediaController
    private lateinit var browser: MediaBrowser
    private lateinit var songs: List<Track>
    private var policy: StrictMode.ThreadPolicy? = null
    private var avoidRepeats = 0

    // The calls of the playback code to the library that ran on the main thread.
    private val calls = CopyOnWriteArrayList<String>()
    private val reports = Executors.newSingleThreadExecutor()

    @Before fun connect() {
        songs = (1..3).map { number ->
            val file = File(app.filesDir, "threads-$number.flac")
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            Track(
                "local:threads-$number",
                "Threads $number",
                "Thread test",
                localUri = Uri.fromFile(file).toString(),
                durationMs = 30_000
            ).also(app.library::save)
        }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        player = MediaController.Builder(context, token).buildAsync().get(20, TimeUnit.SECONDS)
        browser = MediaBrowser.Builder(context, token).buildAsync().get(20, TimeUnit.SECONDS)
        avoidRepeats = app.settings.state.value.avoidRepeatMinutes
        instrumentation.runOnMainSync {
            policy = StrictMode.getThreadPolicy()
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites()
                    .penaltyListener(reports) { violation ->
                        val frames = violation.stackTrace
                        val library = frames.firstOrNull {
                            it.className == LibraryStore::class.java.name
                        }
                        val caller = frames.firstOrNull {
                            it.className.startsWith("io.github.yyan115.opentune.playback.")
                        }
                        if (library != null && caller != null) {
                            calls +=
                                "${caller.className.substringAfterLast(
                                    '.'
                                )}.${caller.methodName} " +
                                "calls LibraryStore.${library.methodName}"
                        }
                    }.build()
            )
        }
    }

    @After fun disconnect() {
        instrumentation.runOnMainSync {
            policy?.let(StrictMode::setThreadPolicy)
            player.stop()
            player.clearMediaItems()
            player.release()
            browser.release()
        }
        app.settings.update { it.copy(avoidRepeatMinutes = avoidRepeats) }
        reports.shutdown()
    }

    private fun await(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 25_000
        while (true) {
            var now = false
            instrumentation.runOnMainSync { now = met() }
            if (now) return
            assertTrue("No sign of $what after 25 s", System.currentTimeMillis() < end)
            Thread.sleep(100)
        }
    }

    /**
     * Waits until the reports of StrictMode are in. They arrive on their own thread, each behind
     * the ones before it, and the main thread has made its reports when it has come to rest.
     */
    private fun awaitTheReports() {
        instrumentation.waitForIdleSync()
        val _ = reports.submit {}.get(10, TimeUnit.SECONDS)
    }

    // Fixes: Player freezing while the library is busy with a long write
    @Test fun noCallOfThePlaybackServiceToTheLibraryRunsOnTheMainThread() {
        // A call that is planted on the main thread shows that the watch sees one.
        instrumentation.runOnMainSync {
            runBlocking { val _ = BrowseTree(app).children("recent") }
        }
        awaitTheReports()
        assertTrue("The watch sees no call of the library", calls.isNotEmpty())
        calls.clear()

        // A controller asks for an item of the library.
        var item: com.google.common.util.concurrent.ListenableFuture<*>? = null
        instrumentation.runOnMainSync { item = browser.getItem(songs[0].id) }
        checkNotNull(item).get(20, TimeUnit.SECONDS)

        // A car picks a song that is not in its list any more, and the service tries it alone.
        // Nothing of it can play, so the request fails. The controller shows the song that it
        // asked for until then, and takes it back with the answer.
        val picked = "in:recent|local:threads-gone"
        val asked = System.currentTimeMillis()
        instrumentation.runOnMainSync {
            player.setMediaItem(MediaItem.Builder().setMediaId(picked).build())
        }
        await("the answer to the pick") {
            app.debugLog.entries().any {
                it.at >= asked && "not in its list any more" in it.text
            } && player.currentMediaItem?.mediaId != picked
        }

        // Shuffle moves the songs that played lately to the end, which asks the library.
        app.settings.update { it.copy(avoidRepeatMinutes = 60) }
        instrumentation.runOnMainSync {
            player.setMediaItems(songs.map(app.sources::unresolved))
            player.shuffleModeEnabled = true
        }
        await("the shuffled queue") { player.shuffleModeEnabled && player.mediaItemCount == 3 }
        instrumentation.runOnMainSync { player.shuffleModeEnabled = false }

        // An output that opens is written to the log with where its song comes from, which is read
        // in the library for a song of TIDAL. Android 15 lets an app start to play only while its
        // screen is open.
        val download = songs[0].copy(
            id = "9001",
            title = "Threads Download"
        ).also(app.library::save)
        val started = System.currentTimeMillis()
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.runOnMainSync {
                player.setMediaItem(app.sources.unresolved(download))
                player.prepare()
                player.play()
            }
            await("the song plays") { player.isPlaying }
            await("the output of the song") {
                app.debugLog.entries().any {
                    it.at >= started && it.text.startsWith("output opened")
                }
            }
            awaitTheReports()
        }
        assertTrue(
            "The main thread calls the library: ${calls.distinct()}",
            calls.isEmpty()
        )
    }
}
