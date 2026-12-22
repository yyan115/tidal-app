package io.github.yyan115.opentune

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenedOutput
import io.github.yyan115.opentune.playback.OutputReads
import io.github.yyan115.opentune.playback.PlatformOutputs
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioTrack

private const val STEREO = 12

/**
 * What the outputs of the app do when Android sends their sound to another device. What Android
 * said when an output opened does not hold for ever: a listener moves the sound from a Bluetooth
 * headset to the USB DAC in the output menu of Android while a song plays. The track of the output
 * names its device then, and sound that goes to a USB device through the mixer is reported.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SoundThroughMixerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** A connected DAC. [plays] is what Android says about it, and [held] is the format of it. */
    private class Port(var plays: Boolean) : MixerPort {
        private val dac = Dac(3, "DAC")
        var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac.takeIf { plays }
        override fun offered(dac: Dac) = listOf(DacFormat(48_000, 16, STEREO))
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    /** The outputs of a player with a song that began on the connection of [port] or beside it. */
    private inner class Player(
        private val port: Port,
        private val setting: Boolean = true,
        routed: (AudioTrack) -> Dac? = OutputReads::usbDac
    ) {
        val opened = mutableListOf<OpenedOutput>()

        /** The number of the output of each report. */
        val reported = mutableListOf<Int>()
        private val events = object : BitPerfectOutputProvider.Events {
            override fun playsThroughMixer(dac: Dac, output: OpenedOutput) {
                reported += opened.indexOf(output)
            }
        }
        private val outputs = PlatformOutputs(
            { BitPerfectControl(port) { setting } },
            { opened += it },
            events,
            routed = routed
        )
        val sink: AudioSink = outputs.build(context, false, false)
        private val audio = ByteBuffer.allocateDirect(4_096).order(ByteOrder.LITTLE_ENDIAN)

        init {
            sink.configure(
                AudioSink.AudioSinkConfig.Builder(
                    Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                        .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2)
                        .setSampleRate(48_000).build()
                ).build()
            )
            sink.play()
            open()
        }

        /** Hands the audio over once. The library accepts only the same buffer until it took it. */
        fun handAudioOver() {
            if (!audio.hasRemaining()) audio.clear()
            sink.handleBuffer(audio, 0, 1)
        }

        /** Hands audio over until an output opened. */
        fun open() {
            val before = opened.size
            repeat(10) {
                if (opened.size == before) {
                    handAudioOver()
                    SystemClock.sleep(50)
                }
            }
            assertEquals("Outputs that opened", before + 1, opened.size)
        }
    }

    private fun sendTo(type: Int?) {
        ShadowAudioTrack.setRoutedDevice(
            type?.let { AudioDeviceInfoBuilder.newBuilder().setType(it).build() }
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun reset() = sendTo(null)

    // Fixes: Bit-perfect USB output skipped after a switch from Bluetooth
    // Fixes the kind (table): Bit-perfect USB output skipped after a switch from Bluetooth
    @Test fun soundThatGoesToAUsbDeviceWithoutAConnectionIsReported() {
        val devices = listOf(
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            null
        )
        val wrong = mutableListOf<String>()
        for (setting in listOf(true, false)) {
            for (connection in listOf("none", "held", "lost", "of another format")) {
                for (playing in listOf(true, false)) {
                    for (device in devices) {
                        sendTo(null)
                        val port = Port(plays = connection != "none")
                        val player = Player(port, setting)
                        if (connection == "lost") port.held = null
                        if (connection == "of another format") {
                            port.held = DacFormat(96_000, 24, STEREO)
                        }
                        if (!playing) player.sink.pause()
                        sendTo(device)
                        val usb = device == AudioDeviceInfo.TYPE_USB_DEVICE ||
                            device == AudioDeviceInfo.TYPE_USB_HEADSET
                        val expected = setting && connection != "held" && playing && usb
                        if (player.reported != if (expected) listOf(0) else emptyList<Int>()) {
                            wrong += "setting $setting, connection $connection, playing " +
                                "$playing, device $device: ${player.reported}"
                        }
                        player.sink.release()
                    }
                }
            }
        }
        assertEquals("Cases that were reported wrongly", emptyList<String>(), wrong)
    }

    @Test fun soundThatMovedDuringAPauseIsReportedWhenThePlayerStarts() {
        val player = Player(Port(plays = false))
        player.sink.pause()
        sendTo(AudioDeviceInfo.TYPE_USB_DEVICE)
        assertEquals("A paused player has no sound", emptyList<Int>(), player.reported)
        player.sink.play()
        assertEquals(listOf(0), player.reported)
        // Every start is one more chance for the sound to go there.
        player.sink.pause()
        player.sink.play()
        assertEquals(listOf(0, 0), player.reported)
    }

    /** Android tells of a change of the device once, and can fail to name the device just then. */
    @Test fun theDeviceIsAskedForOnceASecondWithoutAReportOfAndroid() {
        var asked = 0
        var device: Dac? = null
        val player = Player(Port(plays = false), routed = { device.also { asked++ } })
        device = Dac(3, "DAC")
        asked = 0
        val start = SystemClock.elapsedRealtime()
        player.handAudioOver()
        assertEquals("Asked again at once", 0, asked)
        while (SystemClock.elapsedRealtime() - start < 899) {
            SystemClock.sleep(100)
            player.handAudioOver()
        }
        assertEquals("Reported before a second was over", emptyList<Int>(), player.reported)
        SystemClock.sleep(200)
        player.handAudioOver()
        assertEquals(listOf(0), player.reported)
        assertEquals("Questions", 1, asked)
    }

    @Test fun soundIsReportedOnceForAnOutputAndNeverForOneThatClosed() {
        val port = Port(plays = false)
        val player = Player(port)
        sendTo(AudioDeviceInfo.TYPE_USB_DEVICE)
        sendTo(AudioDeviceInfo.TYPE_USB_HEADSET)
        assertEquals("One report for the output", listOf(0), player.reported)
        // The player opens another output, which gets its connection.
        port.plays = true
        player.sink.flush()
        player.open()
        shadowOf(Looper.getMainLooper()).idle()
        sendTo(AudioDeviceInfo.TYPE_USB_DEVICE)
        assertEquals("No report for an output with a connection", listOf(0), player.reported)
        assertEquals(DacFormat(48_000, 16, STEREO), player.opened.last().bitPerfect)
    }
}
