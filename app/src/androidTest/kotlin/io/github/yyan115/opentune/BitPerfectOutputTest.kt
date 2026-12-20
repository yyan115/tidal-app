package io.github.yyan115.opentune

import android.media.AudioFormat
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.ConvertingOutput
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android takes the outputs that a bit-perfect connection needs: whole numbers of 24 and 32 bits at high sample rates, written from float and from
 * 16-bit samples. The device that asks for them is a made up one, and the audio goes to the output of this phone.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BitPerfectOutputTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class MadeUpDac(private val format: DacFormat) : MixerPort {
        override fun connected() = listOf(Dac(1, "Made up"))
        override fun playing() = Dac(1, "Made up")
        override fun offered(dac: Dac) = listOf(format)
        override fun prefer(dac: Dac, format: DacFormat) = true
        override fun preferred(dac: Dac) = format
        override fun clear(dac: Dac) = Unit
    }

    private fun check(encoding: Int, rate: Int, bits: Int) {
        assumeTrue("Whole numbers of 24 and 32 bits need Android 12", Build.VERSION.SDK_INT >= 31)
        var failure: Throwable? = null
        var opened = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching {
                val base = AudioTrackAudioOutputProvider.Builder(context).build()
                val control =
                    BitPerfectControl(
                        MadeUpDac(DacFormat(rate, bits, AudioFormat.CHANNEL_OUT_STEREO))
                    ) {
                        true
                    }
                val provider = BitPerfectOutputProvider(base, { control }, { opened = it.encoding })
                val format = Format.Builder().setSampleMimeType(
                    MimeTypes.AUDIO_RAW
                ).setPcmEncoding(encoding).setChannelCount(2).setSampleRate(rate).build()
                val config = provider.getOutputConfig(
                    AudioOutputProvider.FormatConfig.Builder(
                        format
                    ).setEnableHighResolutionPcmOutput(true).build()
                )
                val output: AudioOutput = provider.getAudioOutput(config)
                try {
                    assertTrue("$output", output is ConvertingOutput)
                    val track =
                        ((output as ConvertingOutput).device as AudioTrackAudioOutput).audioTrack
                    assertEquals(
                        if (bits ==
                            24
                        ) {
                            AudioFormat.ENCODING_PCM_24BIT_PACKED
                        } else {
                            AudioFormat.ENCODING_PCM_32BIT
                        },
                        track.format.encoding
                    )
                    assertEquals(rate, track.sampleRate)
                    output.play()
                    val frames = 2_048
                    val sample = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
                    val buffer = ByteBuffer.allocateDirect(
                        frames * 2 * sample
                    ).order(ByteOrder.nativeOrder())
                    var written = 0
                    repeat(50) {
                        if (!buffer.hasRemaining() || written == 0) buffer.clear()
                        if (output.write(buffer, 0, 0)) written++
                        Thread.sleep(5)
                    }
                    assertTrue("Whole buffers were taken: $written", written > 0)
                } finally {
                    output.release()
                }
            }.onFailure { failure = it }
        }
        failure?.let { throw it }
        assertEquals(if (bits == 24) C.ENCODING_PCM_24BIT else C.ENCODING_PCM_32BIT, opened)
    }

    @Test fun floatSamplesGoOutAs24Bits() = check(C.ENCODING_PCM_FLOAT, 96_000, 24)

    @Test fun floatSamplesGoOutAs32Bits() = check(C.ENCODING_PCM_FLOAT, 192_000, 32)

    @Test fun sixteenBitSamplesGoOutAs32Bits() = check(C.ENCODING_PCM_16BIT, 44_100, 32)
}
