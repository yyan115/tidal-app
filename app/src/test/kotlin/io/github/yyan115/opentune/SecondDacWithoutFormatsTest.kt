package io.github.yyan115.opentune

import android.media.AudioDeviceInfo
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OutputReads
import io.github.yyan115.opentune.playback.PlaybackPath
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioTrack

private const val STEREO = 12

/**
 * Android moves the sound of a song from a USB DAC to a second one that has no bit-perfect format.
 * The song does not play on through the mixer.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SecondDacWithoutFormatsTest {
    @get:Rule val stage = ServiceStage()

    private class Usb : MixerPort {
        private val good = Dac(3, "Good DAC")
        val plain = Dac(4, "Plain DAC")

        @Volatile var now: Dac = good

        /** Whether Android fails in place of giving an empty list of formats. */
        @Volatile var emptyFails = false
        private val held = HashMap<Int, DacFormat>()
        override fun connected() = listOf(good, plain)
        override fun playing() = now
        override fun offered(dac: Dac): List<DacFormat> {
            if (dac.id == good.id) return listOf(DacFormat(8_000, 16, STEREO))
            check(!emptyFails) { "an empty list" }
            return emptyList()
        }
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held[dac.id] = format
            return true
        }
        override fun preferred(dac: Dac) = held[dac.id]
        override fun clear(dac: Dac) {
            val _ = held.remove(dac.id)
        }
    }

    private val usb = Usb()
    private val details get() = checkNotNull(PlaybackPath.state.value)

    @Before fun connect() {
        stage.app.mixerPort = usb
        stage.app.settings.update { it.copy(bitPerfect = true) }
        ShadowAudioTrack.setRoutedDevice(
            AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_DEVICE).build()
        )
        stage.app.routedDac = { usb.now }
    }

    @After fun leave() {
        stage.app.routedDac = OutputReads::usbDac
    }

    private fun assertStopsOnTheSecondDac(emptyFails: Boolean) {
        usb.emptyFails = emptyFails
        stage.play(stage.songs(3))
        stage.until("the details say Bit-perfect") { details.bitPerfect }
        stage.pass(2_000)
        idleEveryThread()
        assertNull(stage.app.outputStopped.value)
        usb.now = usb.plain
        stage.pass(5_000)
        idleEveryThread()
        stage.pass(5_000)
        assertNotNull("The song says why it stopped", stage.app.outputStopped.value)
        assertFalse("The song stopped", stage.player.isPlaying)
    }

    @Test fun aDacWithoutFormatsGetsNoSongThroughTheMixer() = assertStopsOnTheSecondDac(false)

    @Test fun aDacWhoseListOfFormatsFailsGetsNoSongThroughTheMixer() = assertStopsOnTheSecondDac(
        true
    )
}
