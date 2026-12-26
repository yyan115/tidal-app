package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.playback.PlaybackCommands
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.rules.ExternalResource

/**
 * Empties the player and its saved queue before a test starts. The device tests share one app. The
 * player can still hold the queue of an earlier test, and the app restores the saved queue when its
 * screen connects to the player, which can be after a test asked the screen for an empty queue.
 * This rule runs before the screen starts, so the screen finds neither queue.
 *
 * The player also keeps the wish to play, repeat, shuffle and the sleep timer while its service
 * lives, and an empty player keeps them too. A test that left repeat on made the single song of a
 * later test start again and again, and a test that left the wish to play on made a song play that
 * a later test had only prepared. So every one of them is taken back, and a test that wants a song
 * to play asks for it.
 *
 * After the test, the rule checks that the player had no error inside itself. [LibraryCleanup]
 * empties the player when a test has ended, so that no song of it goes on into the next test.
 */
@UnstableApi
class EmptyPlayer : ExternalResource() {
    override fun before() {
        empty()
        started = System.currentTimeMillis()
    }

    /** Takes the queue out of the player and out of the store, and waits until both are empty. */
    fun empty() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val saved = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        fun savedTracks(): Int = saved.getString("queue", null)?.let { text ->
            runCatching { JsonCodec.decodeTracks(text).size }.getOrDefault(0)
        }
            ?: 0
        fun connect() = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
        val player = connect()
        var held = 0
        instrumentation.runOnMainSync {
            held = player.mediaItemCount
            player.stop()
            player.clearMediaItems()
            player.playWhenReady = false
            player.repeatMode = Player.REPEAT_MODE_OFF
            player.shuffleModeEnabled = false
            // Without a time in it, the command ends the timer.
            player.sendCustomCommand(PlaybackCommands.SleepTimer, Bundle.EMPTY)
        }
        // The player takes the commands of a controller one after another, and drops the ones that
        // still wait when the controller leaves. So this controller stays until another one reads
        // the player as the commands leave it.
        fun taken(): Boolean {
            val other = connect()
            var done = false
            instrumentation.runOnMainSync {
                done = other.mediaItemCount == 0 && !other.playWhenReady &&
                    other.repeatMode == Player.REPEAT_MODE_OFF && !other.shuffleModeEnabled &&
                    other.sessionExtras.getLong(PlaybackCommands.EXTRA_ENDS_AT) == 0L &&
                    !other.sessionExtras.getBoolean(PlaybackCommands.EXTRA_AT_TRACK_END)
                other.release()
            }
            return done
        }
        val settled = System.currentTimeMillis() + 10_000
        while (!taken()) {
            check(System.currentTimeMillis() < settled) {
                "The player did not take the commands that empty it"
            }
            Thread.sleep(50)
        }
        // The service writes the queue a moment after a change. An empty player writes nothing, so
        // the saved queue is removed here.
        if (held == 0) saved.edit().remove("queue").commit()
        val end = System.currentTimeMillis() + 10_000
        while (savedTracks() > 0 && System.currentTimeMillis() < end) Thread.sleep(50)
        instrumentation.runOnMainSync { player.release() }
        check(savedTracks() == 0) { "The saved queue of an earlier test is still there" }
    }

    private var started = 0L

    /**
     * The player skips a song after an error inside itself, so a test can pass although a song was
     * lost. No test of the player may have one.
     */
    override fun after() {
        val app = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
        val errors = app.debugLog.entries().filter {
            it.at >= started && "ERROR_CODE_FAILED_RUNTIME_CHECK" in it.text
        }.map { it.text }
        if (errors.isNotEmpty()) {
            throw AssertionError("The player had an error inside itself during the test: $errors")
        }
    }
}
