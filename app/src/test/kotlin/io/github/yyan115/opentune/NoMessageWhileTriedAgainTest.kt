package io.github.yyan115.opentune

import android.media.AudioTrack
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A sound output of Android that fails, and that the service tries again. The screen says that
 * playback stopped only when it did.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class NoMessageWhileTriedAgainTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    /** How many of the next outputs take no sound, and how many of them there were. */
    private var failures = 0
    private var failed = 0

    private val stopped get() = stage.app.getString(R.string.error_playback_stopped)
    private val shown get() = stage.model.state.value.playback.error

    @Before fun breakTheOutput() {
        stage.app.audioOutputs = { output ->
            val broken = failures > 0
            if (broken) {
                failures--
                failed++
            }
            object : TimedOutput(output) {
                override fun write(
                    buffer: ByteBuffer,
                    encodedAccessUnitCount: Int,
                    presentationTimeUs: Long
                ): Boolean {
                    if (broken) {
                        throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, false)
                    }
                    return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                }
            }
        }
    }

    /** The player says that it plays before the output has taken the first sound. */
    private fun heard(afterFailures: Int) = failed == afterFailures && stage.player.isPlaying &&
        stage.player.currentPosition > 1_000

    /** Lets time pass until [done], and checks that no message is shown on the way. */
    private fun untilWithoutAMessage(what: String, done: () -> Boolean) = stage.until(what) {
        assertNull("$what: a message is shown", shown)
        done()
    }

    // Fixes: Message about the connection while the sound output is tried again
    @Test fun nothingIsSaidWhileTheSongIsTriedAgain() {
        // The first try comes at once, the next ones after one and after three seconds.
        failures = 3
        stage.model.play(stage.songs(1))
        untilWithoutAMessage("the song plays") { heard(afterFailures = 3) }
        assertEquals("Failures before it played", 3, failed)
    }

    // Fixes the kind (table): Message about the connection while the sound output is tried again
    @Test fun theMessageComesWhenNoTryIsLeftAtAnyNumberOfFailures() {
        for (count in 1..3) {
            stage.model.stopPlayback()
            stage.until("$count: the queue is empty") { stage.player.mediaItemCount == 0 }
            failures = count
            failed = 0
            stage.model.play(stage.songs(1))
            untilWithoutAMessage("$count failures: the song plays") { heard(afterFailures = count) }
        }
        stage.model.stopPlayback()
        stage.until("the queue is empty") { stage.player.mediaItemCount == 0 }
        failures = Int.MAX_VALUE
        stage.model.play(stage.songs(1))
        stage.until("the message of a stop") { shown == stopped }
        assertEquals(Player.STATE_IDLE, stage.player.playbackState)
    }
}
