package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.rules.ExternalResource

/**
 * Empties the player and its saved queue before a test starts.
 * The device tests share one app. The player can still hold the queue of an earlier test, and the app restores the saved queue when its
 * screen connects to the player, which can be after a test asked the screen for an empty queue. This rule runs before the screen starts,
 * so the screen finds neither queue. After the test, it checks that the player had no error inside itself.
 */
@UnstableApi
class EmptyPlayer : ExternalResource() {
    override fun before() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val saved = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        fun savedTracks(): Int = saved.getString("queue", null)?.let { text ->
            runCatching { JsonCodec.decodeTracks(text).size }.getOrDefault(0)
        }
            ?: 0
        val player = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
        var held = 0
        instrumentation.runOnMainSync {
            held = player.mediaItemCount
            player.stop()
            player.clearMediaItems()
        }
        // The service writes the queue a moment after a change. An empty player writes nothing, so the saved queue is removed here.
        if (held == 0) saved.edit().remove("queue").commit()
        val end = System.currentTimeMillis() + 10_000
        while (savedTracks() > 0 && System.currentTimeMillis() < end) Thread.sleep(50)
        instrumentation.runOnMainSync { player.release() }
        check(savedTracks() == 0) { "The saved queue of an earlier test is still there" }
        started = System.currentTimeMillis()
    }

    private var started = 0L

    /** The player skips a song after an error inside itself, so a test can pass although a song was lost. No test of the player may have one. */
    override fun after() {
        val app = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
        val errors = app.debugLog.entries().filter {
            it.at >= started &&
                "ERROR_CODE_FAILED_RUNTIME_CHECK" in it.text
        }.map { it.text }
        if (errors.isNotEmpty()) {
            throw AssertionError(
                "The player had an error inside itself during the test: $errors"
            )
        }
    }
}
