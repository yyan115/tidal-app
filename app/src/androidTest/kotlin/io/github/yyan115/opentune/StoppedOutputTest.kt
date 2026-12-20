package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An audio output that stops while a song plays, as a hung USB device does, from the real player to the message on the screen. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class StoppedOutputTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val stopped = AtomicBoolean(false)

    /**
     * Behaves as the output of an emulator whose audio hardware was stopped: it takes a little more audio and then none, and the position that it
     * reports wanders by a fraction of a second.
     */
    private inner class StuckOutput(output: AudioOutput) : ForwardingAudioOutput(output) {
        private var taken = 0
        private var at: Long? = null

        override fun write(
            buffer: ByteBuffer,
            encodedAccessUnitCount: Int,
            presentationTimeUs: Long
        ): Boolean {
            if (stopped.get() && ++taken > 30) return false
            return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        }

        override fun getPositionUs(): Long {
            val real = super.getPositionUs()
            if (!stopped.get()) return real
            val where = at ?: real.also { at = it }
            return (where + Random.nextLong(-300_000, 300_000)).coerceAtLeast(0)
        }
    }

    private fun logged(text: String) = app.debugLog.entries().count {
        it.text.startsWith("$text: ")
    }

    @After fun restore() {
        stopped.set(false)
        compose.runOnIdle {
            app.audioOutputs = { it }
            app.outputStopped.value = null
            model.stopPlayback()
            model.settings { it.copy(offline = false) }
        }
    }

    @Test fun theOutputIsOpenedAgainOnceAndThenPlaybackPausesWithAMessage() {
        val file = File(app.filesDir, "stopped.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input ->
            file.outputStream().use(input::copyTo)
        }
        val song =
            Track(
                "local:stopped",
                "Stopped Output",
                "Output test",
                localUri = Uri.fromFile(file).toString(),
                durationMs = 30_000
            )
        app.library.save(song)
        compose.runOnIdle {
            model.stopPlayback()
            app.audioOutputs = { StuckOutput(it) }
            model.settings { it.copy(offline = true, welcomeDone = true, setupPending = false) }
        }
        compose.runOnIdle { model.play(listOf(song)) }
        compose.waitUntil(25_000) { model.state.value.playback.playing }
        val restarts = logged(RESTARTED)
        val pauses = logged(PAUSED)

        stopped.set(true)
        compose.waitUntil(20_000) { logged(RESTARTED) == restarts + 1 }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText(
                "Audio output is not responding"
            ).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(pauses + 1, logged(PAUSED))
        assertEquals("One new output for a song", restarts + 1, logged(RESTARTED))
        assertFalse(model.state.value.playback.playing)
        // The line names what Android said about the output when it stood still.
        val line = app.debugLog.entries().last { it.text.startsWith("$PAUSED: ") }.text
        assertTrue(
            line,
            line.contains("frames played in ") && line.contains(" underruns, routed to ") &&
                line.contains("track ")
        )

        compose.onNodeWithText("View debug log").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("debug-log-text").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        val RESTARTED = Fault.OUTPUT_STALLED.text
        val PAUSED = Fault.OUTPUT_STALLED_AGAIN.text
    }
}
