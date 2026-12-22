package io.github.yyan115.opentune

import android.content.ComponentName
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * The device tests share one player, which keeps repeat and shuffle while its service lives. A test
 * that starts with [EmptyPlayer] finds both off, whatever a test before it left.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class EmptyPlayerTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun connect(): MediaController {
        val context = instrumentation.targetContext
        return MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
    }

    /** Repeat and shuffle of the player, as a controller that connects now reads them. */
    private fun settings(): Pair<Int, Boolean> {
        val player = connect()
        var read = Player.REPEAT_MODE_OFF to false
        instrumentation.runOnMainSync {
            read = player.repeatMode to player.shuffleModeEnabled
            player.release()
        }
        return read
    }

    @Test fun repeatAndShuffleOfAnEarlierTestAreOffWhenATestStarts() {
        // The controller of the earlier test stays until the player has taken both, because the
        // player drops the commands of a controller that has left.
        val earlier = connect()
        try {
            instrumentation.runOnMainSync {
                earlier.repeatMode = Player.REPEAT_MODE_ONE
                earlier.shuffleModeEnabled = true
            }
            val end = System.currentTimeMillis() + 10_000
            while (settings() != (Player.REPEAT_MODE_ONE to true)) {
                assertTrue("The player takes repeat and shuffle", System.currentTimeMillis() < end)
                Thread.sleep(100)
            }
        } finally {
            instrumentation.runOnMainSync(earlier::release)
        }
        var found: Pair<Int, Boolean>? = null
        EmptyPlayer().apply(
            object : Statement() {
                override fun evaluate() {
                    found = settings()
                }
            },
            Description.EMPTY
        ).evaluate()
        assertEquals("Repeat is off", Player.REPEAT_MODE_OFF, found?.first)
        assertFalse("Shuffle is off", found?.second ?: true)
    }
}
