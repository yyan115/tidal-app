package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The playback service counts a song as played once it was listened to for 30 seconds. The song
 * that plays when the service ends is counted like any other.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LastPlayTest {
    @get:Rule(order = -4)
    val freeService = FreePlayerService()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private lateinit var track: Track
    private var player: MediaController? = null

    @Before fun prepare() {
        val file = File(app.filesDir, "last-play.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        track = Track(
            "local:last-play",
            "Last Play",
            "Last play test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000
        )
        app.library.save(track)
    }

    @After fun clean() {
        player?.let { instrumentation.runOnMainSync(it::release) }
    }

    private fun await(
        what: String,
        seconds: Long = 25,
        why: () -> String = { "" },
        met: () -> Boolean
    ) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!met()) {
            if (System.currentTimeMillis() >= end) fail("$what. ${why()}")
            Thread.sleep(200)
        }
    }

    // Fixes: Play count of the last song lost when playback stops
    @Test fun theSongThatPlaysWhenTheServiceEndsIsCounted() {
        val begin = System.currentTimeMillis()
        val controller = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
        player = controller
        // Android 15 lets an app start to play only while its screen is open. The song goes on when
        // the screen closes.
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.runOnMainSync {
                controller.setMediaItem(app.sources.unresolved(track))
                controller.prepare()
                controller.play()
            }
            await("the song plays") {
                var playing = false
                instrumentation.runOnMainSync { playing = controller.isPlaying }
                playing
            }
        }
        // The time that counts is the time of listening and not the position, so it is counted
        // while the song plays. The song lasts 30 seconds and goes back to its start before it
        // ends.
        var heard = 0L
        var looked = SystemClock.elapsedRealtime()
        val end = looked + 120_000
        while (heard < 33_000) {
            check(SystemClock.elapsedRealtime() < end) { "The song played only $heard ms" }
            Thread.sleep(500)
            instrumentation.runOnMainSync {
                val now = SystemClock.elapsedRealtime()
                if (controller.isPlaying) heard += now - looked
                looked = now
                if (controller.currentPosition > 20_000) controller.seekTo(0)
            }
        }
        instrumentation.runOnMainSync(controller::release)
        player = null
        // A phone that is busy starts the work of a coroutine late. Every thread for background
        // work is taken until the service has ended, so that the work of the service has to wait.
        val workers = CoroutineScope(Dispatchers.IO)
        val release = CountDownLatch(1)
        val taken = AtomicInteger()
        val threads = maxOf(64, Runtime.getRuntime().availableProcessors())
        repeat(threads * 2) {
            workers.launch {
                taken.incrementAndGet()
                release.await()
            }
        }
        try {
            await("the background threads are taken") { taken.get() >= threads }
            context.stopService(Intent(context, PlaybackService::class.java))
            await("the service ends", why = ::playerServiceHolders) {
                app.debugLog.entries().any {
                    it.at >= begin && it.text == "playback service stopped"
                }
            }
            Thread.sleep(500)
        } finally {
            release.countDown()
            workers.cancel()
        }
        await("the play is in the history", seconds = 10) {
            app.library.topTracks(begin).any { it.track.id == track.id }
        }
        assertEquals(1, app.library.topTracks(begin).single { it.track.id == track.id }.plays)
    }
}
