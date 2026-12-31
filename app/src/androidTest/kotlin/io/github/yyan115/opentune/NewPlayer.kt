package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.rules.ExternalResource

/**
 * Gives a test a player that no test has used before. An emptied player keeps its last queue in
 * its session and in its statistics until further songs play, and ten thousand songs take 17 MB
 * there. A test that measures memory would start with the songs of the test before and lose them
 * in its middle, so that it would find a list smaller than it is.
 *
 * The player writes the song that it gets here into the library, so this rule has a higher order
 * than [LibraryCleanup], which takes the song out again.
 */
@UnstableApi
class NewPlayer : ExternalResource() {
    override fun before() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as OpenTuneApp
        val service = ComponentName(app, PlaybackService::class.java)
        val controller = MediaController.Builder(app, SessionToken(app, service)).buildAsync()
            .get(SECONDS, TimeUnit.SECONDS)
        // Android can keep the session for some time after its service has ended, so a queue of one
        // song takes the place of the last one in it.
        val song = app.sources.unresolved(Track("local:before", "Before", "Before"))
        instrumentation.runOnMainSync {
            controller.stop()
            controller.setMediaItem(song)
        }
        waitFor("The player takes a queue of one song") {
            var songs = 0
            instrumentation.runOnMainSync {
                songs = PlaybackService.openSession?.player?.mediaItemCount ?: 0
            }
            songs == 1
        }
        instrumentation.runOnMainSync {
            controller.clearMediaItems()
            controller.release()
        }
        app.stopService(Intent().setComponent(service))
        waitFor("The service of the player ends") { PlaybackService.openSession == null }
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + SECONDS * 1_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "$what: not after $SECONDS seconds" }
            Thread.sleep(20)
        }
    }

    private companion object {
        const val SECONDS = 20L
    }
}
