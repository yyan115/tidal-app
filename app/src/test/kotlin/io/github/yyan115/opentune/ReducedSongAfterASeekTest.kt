package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val STEREO = 12

/**
 * A song of 32 bits reaches the output with 24, which is allowed while no USB DAC plays. The DAC
 * takes over while the song is paused, and a move of the position opens a new output for it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ReducedSongAfterASeekTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    /** A DAC that takes 24 bits, which media plays on only while [plays]. */
    private class Usb : MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null

        @Volatile var plays = false

        override fun connected() = listOf(dac)

        override fun playing() = dac.takeIf { plays }

        override fun offered(dac: Dac) = listOf(16, 24).map { DacFormat(8_000, it, STEREO) }

        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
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
    }

    /** A song of 30 seconds with 32-bit floating point samples. */
    private fun floatSong(): Track {
        val songs = Songs(stage.app.filesDir, count = 1, seconds = 1)
        val wav = SongFiles.floatWav(32, 8_000, 8_000 * 30) { 0.25 }
        val song = songs.add("float", "wav", wav)
        return song.copy(
            id = "local:float",
            durationMs = 30_000,
            localUri = android.net.Uri.fromFile(songs.file("float")).toString()
        )
    }

    // Fixes: Song played with fewer bits on Bit-perfect USB output after a move of the position
    // Fixes the kind (table): Song played with fewer bits on Bit-perfect USB output after a move of the position
    @Test fun aMoveOfAPausedSongDoesNotPlayItReducedOnTheDac() {
        for (place in listOf(0L, 10_000L, 25_000L)) {
            usb.plays = false
            stage.app.outputStopped.value = null
            stage.play(listOf(floatSong()))
            stage.until("$place: the song is heard") { stage.player.currentPosition > 1_000 }
            stage.player.pause()
            usb.plays = true
            stage.player.seekTo(place)
            stage.pass(1_000)
            stage.player.play()
            stage.until("$place: the song stops or goes on") {
                stage.app.outputStopped.value != null ||
                    stage.player.currentPosition > place + 3_000
            }
            assertFalse("$place: the song plays reduced", stage.player.isPlaying)
            assertEquals(
                OutputStop.BitPerfectReduced("32-bit 8 kHz"),
                stage.app.outputStopped.value
            )
            stage.model.stopPlayback()
            stage.until("the queue is empty") { stage.player.mediaItemCount == 0 }
        }
    }

    /** A move on the DAC of a song that arrives whole goes on. */
    @Test fun aMoveOfAWholeSongPlaysOn() {
        usb.plays = true
        stage.play(stage.songs(1, seconds = 30))
        stage.player.pause()
        stage.player.seekTo(10_000)
        stage.player.play()
        stage.until("the song goes on") { stage.player.currentPosition > 12_000 }
        assertNull(stage.app.outputStopped.value)
    }
}
