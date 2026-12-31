package io.github.yyan115.opentune

import android.media.AudioDeviceInfo
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.VideoPlayback
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioTrack

private const val STEREO = 12

/**
 * A song plays on the USB DAC while a paused music video is open, as when a headset starts the
 * songs. The listener moves the slider of the video.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PausedVideoLeavesTheDacTest {
    @get:Rule val stage = ServiceStage()

    private class Usb : MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null

        /** The rate of every format that an output asked for. */
        val asked = java.util.concurrent.CopyOnWriteArrayList<Int>()

        override fun connected() = listOf(dac)

        override fun playing() = dac

        override fun offered(dac: Dac) = listOf(8_000, 48_000).map { DacFormat(it, 16, STEREO) }

        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            asked += format.sampleRate
            return true
        }

        override fun preferred(dac: Dac) = held

        override fun clear(dac: Dac) {
            held = null
        }
    }

    private val usb = Usb()

    @Before fun connect() {
        stage.app.mixerPort = usb
        stage.app.settings.update { it.copy(bitPerfect = true) }
        ShadowAudioTrack.setRoutedDevice(
            AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_DEVICE).build()
        )
    }

    private fun video(): VideoPlayback {
        val file = java.io.File(stage.app.filesDir, "video.wav")
        file.writeBytes(SongFiles.wav(16, 48_000, 48_000 * 20) { it % 1_000 })
        val playback = VideoPlayback(
            stage.app,
            DebugLog.song(Track("video", "Video", "Artist"))
        ) {}
        playback.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        playback.player.prepare()
        return playback
    }

    // Fixes: Song losing Bit-perfect USB output when a paused music video is moved
    // Fixes the kind (table): Song losing Bit-perfect USB output when a paused music video is moved
    @Test fun noMoveOfAPausedVideoTakesTheDacFromTheSong() {
        val video = video()
        stage.play(stage.songs(2))
        stage.pass(2_000)
        usb.asked.clear()
        for (place in listOf(5_000L, 12_000L, 1_000L, 19_000L)) {
            video.player.seekTo(place)
            stage.pass(2_000)
            idleEveryThread()
            assertEquals("$place: the formats that were asked for", listOf<Int>(), usb.asked)
            assertEquals("$place: the song", null, stage.app.outputStopped.value)
            assertEquals("$place: the song plays", true, stage.player.isPlaying)
        }
        // The video gets its own format once the listener plays it and the song is paused.
        stage.player.pause()
        video.player.play()
        stage.until("the video plays on the DAC") { 48_000 in usb.asked }
        video.release()
    }
}
