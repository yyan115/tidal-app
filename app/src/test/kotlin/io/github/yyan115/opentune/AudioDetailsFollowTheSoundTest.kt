package io.github.yyan115.opentune

import android.media.AudioDeviceInfo
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.PlaybackPath
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioTrack

private const val STEREO = 12

/**
 * What the audio details say when Android moves the sound of a song from the USB DAC to another
 * device and back, as a listener does with a Bluetooth headset. The service is the one of the app.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AudioDetailsFollowTheSoundTest {
    @get:Rule val stage = ServiceStage()

    private class Usb : MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac
        override fun offered(dac: Dac) = listOf(DacFormat(8_000, 16, STEREO))
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    @Before fun connect() {
        stage.app.mixerPort = Usb()
        stage.app.settings.update { it.copy(bitPerfect = true) }
    }

    private fun route(type: Int?) {
        ShadowAudioTrack.setRoutedDevice(
            type?.let { AudioDeviceInfoBuilder.newBuilder().setType(it).build() }
        )
        idleEveryThread()
    }

    /** Moves the sound, and what the details say a moment later, longer than the app asks in. */
    private fun moveTo(type: Int?): Boolean {
        route(type)
        stage.pass(1_500)
        idleEveryThread()
        shadowOf(Looper.getMainLooper()).idle()
        return details.bitPerfect
    }

    private val details get() = checkNotNull(PlaybackPath.state.value)

    private fun play() {
        route(AudioDeviceInfo.TYPE_USB_DEVICE)
        stage.play(stage.songs(2))
        stage.until("the details say Bit-perfect") { details.bitPerfect }
    }

    /** A track has no device before it starts, which says nothing about its sound. */
    @Test fun aTrackWithoutADeviceLeavesTheDetailsAsTheyAre() {
        play()
        assertEquals(true, moveTo(null))
        assertEquals(false, moveTo(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals(false, moveTo(null))
    }

    // Fixes: Audio details saying Bit-perfect after the sound moved from the USB DAC to Bluetooth
    @Test fun theDetailsStopToSayBitPerfectOnBluetoothAndSayItAgainOnTheDac() {
        play()
        assertEquals(false, moveTo(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        // The next song of the same format uses the same output.
        stage.player.seekToNextMediaItem()
        stage.pass(2_000)
        assertEquals(false, details.bitPerfect)
        assertEquals(true, moveTo(AudioDeviceInfo.TYPE_USB_DEVICE))
    }

    // Fixes the kind (table): Audio details saying Bit-perfect after the sound moved from the USB DAC to Bluetooth
    @Test fun everyDeviceThatIsNoUsbDeviceEndsBitPerfectAlsoDuringAPause() {
        play()
        val others = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_HDMI
        )
        val said = mutableListOf<Boolean>()
        for (paused in listOf(false, true)) {
            for (other in others) {
                if (paused) stage.player.pause() else stage.player.play()
                said += moveTo(other)
                said += moveTo(AudioDeviceInfo.TYPE_USB_DEVICE)
            }
        }
        assertEquals(List(said.size) { it % 2 == 1 }, said)
    }
}
