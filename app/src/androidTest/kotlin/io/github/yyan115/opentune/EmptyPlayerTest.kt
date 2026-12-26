package io.github.yyan115.opentune

import android.content.ComponentName
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.PlaybackCommands
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * The device tests share one player, which keeps the wish to play, repeat, shuffle and the sleep
 * timer while its service lives. A test that starts with [EmptyPlayer] finds a player that stands
 * still and has none of them, whatever a test before it left.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class EmptyPlayerTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** What the player keeps from one queue to the next. */
    private data class Kept(
        val wantsToPlay: Boolean = false,
        val repeat: Int = Player.REPEAT_MODE_OFF,
        val shuffle: Boolean = false,
        val sleepAtTrackEnd: Boolean = false
    )

    private fun connect(): MediaController {
        val context = instrumentation.targetContext
        return MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
    }

    /** What the player keeps now, as a controller that connects now reads it. */
    private fun kept(): Kept {
        val player = connect()
        var read = Kept()
        instrumentation.runOnMainSync {
            read = Kept(
                player.playWhenReady,
                player.repeatMode,
                player.shuffleModeEnabled,
                player.sessionExtras.getBoolean(PlaybackCommands.EXTRA_AT_TRACK_END)
            )
            player.release()
        }
        return read
    }

    @Test fun aTestStartsFromAPlayerThatKeepsNothingOfAnEarlierTest() {
        val left = Kept(true, Player.REPEAT_MODE_ONE, shuffle = true, sleepAtTrackEnd = true)
        // The controller of the earlier test stays until the player has taken everything, because
        // the player drops the commands of a controller that has left.
        val earlier = connect()
        try {
            instrumentation.runOnMainSync {
                earlier.playWhenReady = left.wantsToPlay
                earlier.repeatMode = left.repeat
                earlier.shuffleModeEnabled = left.shuffle
                earlier.sendCustomCommand(
                    PlaybackCommands.SleepTimer,
                    Bundle().apply { putBoolean(PlaybackCommands.ARG_END_OF_TRACK, true) }
                )
            }
            val end = System.currentTimeMillis() + 10_000
            while (kept() != left) {
                assertTrue("The player takes $left", System.currentTimeMillis() < end)
                Thread.sleep(100)
            }
        } finally {
            instrumentation.runOnMainSync(earlier::release)
        }
        var found: Kept? = null
        EmptyPlayer().apply(
            object : Statement() {
                override fun evaluate() {
                    found = kept()
                }
            },
            Description.EMPTY
        ).evaluate()
        assertEquals(Kept(), found)
    }
}
