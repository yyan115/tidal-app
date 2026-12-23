package io.github.yyan115.opentune

import android.media.AudioTrack
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.ConvertingOutput
import io.github.yyan115.opentune.playback.OutputReads
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource

/**
 * The outputs that Android opened for the player during a test. A test of the output asks here
 * whether a song is heard, and not the screen. The player library tries an output that was refused
 * again for 200 ms before it reports the failure. The player counts as playing in that time, and
 * the screen moves its position on by the clock, so a song that never gets an output looks like
 * one that plays.
 *
 * The rule runs after [EmptyPlayer], so that every output is one of the test, and before the
 * screen starts.
 */
@UnstableApi
class AndroidOutputs : ExternalResource() {
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val tracks = CopyOnWriteArrayList<AudioTrack>()

    /** How many outputs opened, through the mixer of Android or bit-perfect. */
    val opened: Int get() = tracks.size

    /**
     * The encoding of the samples that the output that opened last takes, as Android has it. Null
     * while no output is open.
     */
    val encoding: Int? get() = tracks.lastOrNull()?.format?.encoding

    override fun before() {
        app.audioOutputs = { output -> output.also { tracks += trackOf(it) } }
    }

    override fun after() {
        app.audioOutputs = { it }
    }

    private fun trackOf(output: AudioOutput): AudioTrack {
        val device = if (output is ConvertingOutput) output.device else output
        return (device as AudioTrackAudioOutput).audioTrack
    }

    /** No output opened, so nothing of a song is heard. [log] is what the app wrote meanwhile. */
    fun assertNone(log: List<String>) =
        assertTrue("$opened outputs opened for a song that must not be heard: $log", opened == 0)

    /**
     * How many milliseconds of the output that opened last Android has played, by its own count.
     * Zero while no output is open.
     */
    fun playedMs(): Long {
        val track = tracks.lastOrNull() ?: return 0
        return (OutputReads.playedFrames(track) ?: 0) * 1_000 / track.sampleRate
    }
}
