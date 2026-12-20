package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.OpenTuneRenderers
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The player of the app, built by the code that the playback service uses, plays a song of 16 bits
 * and a song of 24 bits to the end on the fake clock of the Media3 test tools.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayerFakeClockTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    /** A WAV file of one second of silence, with 2 channels at 8 kHz. */
    private fun wav(file: File, bits: Int): String {
        val bytes = 8_000 * 2 * bits / 8
        val buffer = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(8_000)
            .putInt(
                8_000 * 2 * bits / 8
            ).putShort((2 * bits / 8).toShort()).putShort(bits.toShort())
        buffer.put("data".toByteArray()).putInt(bytes)
        file.writeBytes(buffer.array())
        return file.toURI().toString()
    }

    @Test fun aSongOf16BitsAndASongOf24BitsPlayToTheEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val player = buildOpenTunePlayer(
            context,
            OpenTuneRenderers(context, { output, floatSamples, _ ->
                DefaultAudioSink.Builder(output).setEnableFloatOutput(floatSamples).build()
            }),
            DefaultMediaSourceFactory(context),
            FakeClock(true)
        )
        player.setMediaItems(
            listOf(
                MediaItem.fromUri(wav(File(context.cacheDir, "16.wav"), 16)),
                MediaItem.fromUri(wav(File(context.cacheDir, "24.wav"), 24))
            )
        )
        player.prepare()
        player.play()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_ENDED)
        assertEquals(1, player.currentMediaItemIndex)
        player.release()
    }
}
