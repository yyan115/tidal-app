package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.label
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.OutputReads
import io.github.yyan115.opentune.playback.VideoPlayback
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The sound of a music video on a USB DAC with the setting for bit-perfect output on. It arrives
 * sample for sample, and a song that goes on after the video does as well. The video of the test
 * is a file with sound alone, whose samples the test knows, and the USB DAC is made up. It takes
 * 16 bits at 48 kHz and 24 bits at 96 kHz.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class VideoBitPerfectTest {
    @get:Rule(order = -2)
    val dac = MadeUpDac(48_000 to 16, 96_000 to 24)

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val outputs = CopyOnWriteArrayList<RecordedOutput>()

    private companion object {
        /** About a second of audio. */
        const val WRITES_BEFORE_IT_HANGS = 30
        const val WANDER_US = 300_000L

        /** The five seconds of standing still, and room for a slow phone. */
        const val MOST_WAIT_MS = 15_000L
    }
    private var playback: VideoPlayback? = null

    /** How often the screen was told that the video does not play. */
    @Volatile private var failures = 0

    @Before fun prepare() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        app.audioOutputs = { output -> RecordedOutput(output).also { outputs += it } }
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    offline = true,
                    welcomeDone = true,
                    setupPending = false,
                    visualizer = false,
                    equalizer = false,
                    normalization = "off",
                    bitPerfect = true
                )
            }
        }
    }

    @After fun restore() {
        compose.runOnIdle {
            playback?.release()
            app.outputStopped.value = null
            model.stopPlayback()
            model.settings { it.copy(offline = false, bitPerfect = false) }
        }
        app.audioOutputs = { it }
        app.routedDac = OutputReads::usbDac
    }

    private fun sample(index: Int) = ((index * 7_919L + 1_000) % 12_000_001).toInt() - 6_000_000

    private fun file(bits: Int, rate: Int, seconds: Int = 4) =
        File(app.filesDir, "video-$bits-$rate.wav").apply {
            writeBytes(SongFiles.wav(bits, rate, rate * seconds) { sample(it) shr (24 - bits) })
        }

    private fun play(sound: File) = compose.runOnIdle {
        playback = VideoPlayback(app, DebugLog.Song("55", "\"A video\" by Artist")) { failures++ }
            .also {
                it.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(sound)))
                it.player.prepare()
                it.player.playWhenReady = true
            }
    }

    /** The samples of output number [output] after its silence, once there are [count] of them. */
    @IgnorableReturnValue
    private fun written(output: Int, bits: Int, rate: Int, count: Int): List<Int> {
        val lead = rate / 50 * 2
        val size = bits / 8
        compose.waitUntil(40_000) {
            outputs.size > output && outputs[output].bytes().size >= (lead + count) * size
        }
        val data = ByteBuffer.wrap(outputs[output].bytes()).order(ByteOrder.LITTLE_ENDIAN)
        val all = List(lead + count) {
            if (bits == 16) data.getShort().toInt() else SoundCheck.int24(data)
        }
        assertTrue("The output begins with silence", all.take(lead).all { it == 0 })
        return all.drop(lead)
    }

    // Fixes: Music videos not sent through Bit-perfect USB output
    @Test fun theSoundReachesTheDeviceUnchanged() {
        play(file(16, 48_000))
        val samples = written(output = 0, bits = 16, rate = 48_000, count = 96_000)
        assertEquals("16-bit 48 kHz", dac.held?.label())
        samples.forEachIndexed { index, value ->
            assertEquals("Sample $index", sample(index) shr 8, value)
        }
        assertEquals("Reported as failed", 0, failures)
    }

    /** When an output first took no more audio, by the clock of the phone, or 0 before that. */
    private val hungAt = AtomicLong()

    /**
     * Takes no more audio after its first second, and the position that it reports wanders by a
     * fraction of a second, as a hung USB device does.
     */
    private inner class Hung(output: AudioOutput) : ForwardingAudioOutput(output) {
        private var taken = 0
        private var at: Long? = null

        override fun write(
            buffer: ByteBuffer,
            encodedAccessUnitCount: Int,
            presentationTimeUs: Long
        ): Boolean {
            if (++taken > WRITES_BEFORE_IT_HANGS) {
                val _ = hungAt.compareAndSet(0, SystemClock.elapsedRealtime())
                return false
            }
            return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        }

        override fun getPositionUs(): Long {
            val real = super.getPositionUs()
            if (taken <= WRITES_BEFORE_IT_HANGS) return real
            val where = at ?: real.also { at = it }
            return (where + Random.nextLong(-WANDER_US, WANDER_US)).coerceAtLeast(0)
        }
    }

    /** Lets the first [hang] outputs of the video stop taking audio. */
    private fun hangOutputs(hang: Int) {
        app.audioOutputs = { output ->
            // The record of an output takes the one of Android alone, so the hung one is around it.
            val recorded = RecordedOutput(output)
            val hung = outputs.size < hang
            outputs += recorded
            if (hung) Hung(recorded) else recorded
        }
    }

    @Test fun aVideoWhoseOutputStandsStillGoesOnWithAnotherOne() {
        hangOutputs(1)
        play(file(16, 48_000, seconds = 60))
        compose.waitUntil(40_000) { outputs.size == 2 }
        val waited = SystemClock.elapsedRealtime() - hungAt.get()
        assertTrue("The other output came after $waited ms", waited < MOST_WAIT_MS)
        // Two seconds of the video reach the other output, from where it stood and not from
        // its start.
        val heard = written(output = 1, bits = 16, rate = 48_000, count = 96_000)
        val from = (2 until 48_000 * 2 * 30 step 2).firstOrNull { start ->
            (0 until 64).all { heard[it] == sample(start + it) shr 8 }
        }
        assertTrue("The other output does not go on with the video: ${heard.take(8)}", from != null)
        assertEquals("Reported as failed", 0, failures)
        assertEquals("16-bit 48 kHz", dac.held?.label())
    }

    @Test fun aVideoOnADeviceThatStaysStillStopsWithTheNotice() {
        hangOutputs(Int.MAX_VALUE)
        play(file(16, 48_000, seconds = 60))
        compose.waitUntil(60_000) { failures > 0 }
        compose.waitForIdle()
        assertTrue(
            "The notice is ${app.outputStopped.value}",
            app.outputStopped.value is OutputStop.BitPerfect
        )
        assertEquals("Outputs that opened", 2, outputs.size)
        assertEquals("The screen was told once", 1, failures)
        assertNull("The device is free again", dac.held)
    }

    @Test fun aConnectionThatAndroidRefusesIsTriedOnceMoreAndThenTheNoticeComes() {
        val since = System.currentTimeMillis()
        dac.refuses = true
        play(file(16, 48_000))
        compose.waitUntil(25_000) { failures > 0 }
        compose.waitForIdle()
        val log = app.debugLog.entries().filter { it.at >= since }.map { it.text }
        assertTrue(
            "The notice names the format: ${app.outputStopped.value}, $log",
            compose.onAllNodesWithText("The USB DAC stopped responding at 16-bit 48 kHz.")
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertEquals("Outputs that opened", 0, outputs.size)
        assertEquals("The screen was told once", 1, failures)
        val tries = log.count { it.startsWith("bit-perfect output reopens once") }
        assertEquals("Other tries: $log", 1, tries)
        val reasons = log.count { it.startsWith("${Fault.BIT_PERFECT_FAILED.text}: 16-bit 48 kHz") }
        assertEquals("Lines that say why: $log", 1, reasons)
        assertFalse("A song would wait for the video", app.videoPlays)
    }

    // Fixes: Bit-perfect USB output skipped after a switch from Bluetooth
    @Test fun aVideoThatAndroidSendsToTheDacWhileItNamesAnotherDeviceStopsWithTheNotice() {
        val since = System.currentTimeMillis()
        dac.elsewhere = true
        app.routedDac = { dac.connected().single() }
        play(file(16, 48_000))
        compose.waitUntil(25_000) { failures > 0 || outputs.size > 2 }
        compose.waitForIdle()
        val log = app.debugLog.entries().filter { it.at >= since }.map { it.text }
        assertTrue(
            "The notice names the format: ${app.outputStopped.value}, $log",
            compose.onAllNodesWithText("The USB DAC stopped responding at 16-bit 48 kHz.")
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertEquals("One more output was tried: $log", 2, outputs.size)
        assertEquals("The screen was told once", 1, failures)
        assertFalse("A song would wait for the video", app.videoPlays)
    }

    // Fixes: Music videos not sent through Bit-perfect USB output
    @Test fun aSongThatGoesOnAfterAVideoHasItsOwnConnectionAgain() {
        val song = Track(
            "local:before-video",
            "Song before the video",
            "Bit-perfect checks",
            localUri = Uri.fromFile(file(24, 96_000)).toString(),
            durationMs = 4_000
        ).also(app.library::save)
        compose.runOnIdle { model.play(listOf(song)) }
        written(output = 0, bits = 24, rate = 96_000, count = 96_000)
        play(file(16, 48_000))
        written(output = 1, bits = 16, rate = 48_000, count = 48_000)
        compose.waitUntil(10_000) { !model.state.value.playback.playing }
        assertTrue("A paused song waits for the video", app.videoPlays)
        assertEquals("16-bit 48 kHz", dac.held?.label())
        compose.runOnIdle {
            playback?.release()
            playback = null
            model.togglePlay()
        }
        val samples = written(output = 2, bits = 24, rate = 96_000, count = 19_200)
        assertEquals("24-bit 96 kHz", dac.held?.label())
        // The song goes on where it was, which is somewhere in its first seconds.
        val from = (0 until 96_000 * 6 step 2).firstOrNull { start ->
            (0 until 64).all { samples[it] == sample(start + it) }
        }
        assertTrue("The sound is no part of the song: ${samples.take(8)}", from != null)
        samples.forEachIndexed { index, value ->
            assertEquals("Sample ${from!! + index}", sample(from + index), value)
        }
    }
}
