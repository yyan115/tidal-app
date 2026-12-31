package io.github.yyan115.opentune

import android.media.AudioDeviceInfo
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioTrack

private const val STEREO = 12

/**
 * One question that Android does not answer while a song plays on the USB DAC, or while its output
 * opens. Android says nothing about a failed call: it hands over no format, or an empty list.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BitPerfectMissingAnswerTest {
    @get:Rule val stage = ServiceStage()

    private class Usb : MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null

        /** How many of the next questions about the held format get no answer. */
        @Volatile var silent = 0

        /**
         * For how long the audio service of Android gives no answer from the next question about
         * the formats on.
         */
        @Volatile var restartMs = 0L
        private var silentUntil = 0L

        @Volatile var unanswered = 0

        @Volatile var asked = 0

        override fun connected() = listOf(dac)

        override fun playing(): Dac {
            check(SystemClock.elapsedRealtime() >= silentUntil) { "an empty list" }
            return dac
        }

        override fun offered(dac: Dac): List<DacFormat> {
            if (restartMs > 0) {
                silentUntil = SystemClock.elapsedRealtime() + restartMs
                restartMs = 0
            }
            if (SystemClock.elapsedRealtime() < silentUntil) {
                unanswered++
                error("an empty list")
            }
            return listOf(DacFormat(8_000, 16, STEREO))
        }

        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }

        /** For [ms] from now no question is answered, also none about the held format. */
        fun answerNothingFor(ms: Long) {
            silentUntil = SystemClock.elapsedRealtime() + ms
        }

        override fun preferred(dac: Dac): DacFormat? {
            asked++
            if (SystemClock.elapsedRealtime() < silentUntil) {
                unanswered++
                return null
            }
            if (silent == 0) return held
            silent--
            return null
        }

        override fun clear(dac: Dac) {
            held = null
        }
    }

    private val usb = Usb()
    private var outputs = 0

    @Before fun connect() {
        stage.app.mixerPort = usb
        stage.app.audioOutputs = {
            outputs++
            TimedOutput(it)
        }
        stage.app.settings.update { it.copy(bitPerfect = true) }
        ShadowAudioTrack.setRoutedDevice(
            AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_DEVICE).build()
        )
    }

    /** Lets the song play on and checks that it did so on the output that it had. */
    private fun assertPlaysOn(what: String) {
        val before = stage.player.currentPosition
        stage.pass(4_000)
        idleEveryThread()
        assertNull(what, stage.app.outputStopped.value)
        assertEquals("$what: the outputs that opened", 1, outputs)
        assertEquals("$what: the song goes on", true, stage.player.currentPosition > before + 3_000)
    }

    // Fixes: Gap or stop on Bit-perfect USB output after one missing answer of Android
    @Test fun oneMissingAnswerLeavesTheSongOnItsOutput() {
        stage.play(stage.songs(2))
        stage.pass(2_000)
        for (time in 1..3) {
            usb.silent = 1
            stage.until("the answer was missing $time times") { usb.silent == 0 }
            assertPlaysOn("missing answer $time")
        }
    }

    @Test fun aSongPlaysOnWhileAndroidAnswersNothing() {
        stage.play(stage.songs(2))
        stage.pass(2_000)
        usb.answerNothingFor(3_000)
        assertPlaysOn("the audio service does not answer")
        assertTrue("A question got no answer", usb.unanswered > 0)
    }

    // Fixes: Song stopped as unavailable on Bit-perfect USB output when Android gave no list of formats
    @Test fun aSongWhoseFormatsAreNotListedIsTriedAgain() {
        // Longer than the player library goes on to open an output by itself.
        usb.restartMs = 300
        stage.model.play(stage.songs(2))
        stage.until("the song plays or stops") {
            stage.player.currentPosition > 1_000 || stage.app.outputStopped.value != null
        }
        assertTrue("A question got no answer", usb.unanswered > 0)
        assertNull(stage.app.outputStopped.value)
        assertEquals(1, outputs)
    }
}
