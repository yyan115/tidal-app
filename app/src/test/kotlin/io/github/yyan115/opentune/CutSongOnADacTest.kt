package io.github.yyan115.opentune

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.PlatformOutputs
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val RATE = 48_000
private const val STEREO = 12
private const val FRAME = 4

/** 20 ms of silence, which the fade of the player library lies on. */
private const val LEAD = RATE / 50 * FRAME

/**
 * What a USB DAC gets of songs whose format tells the player to cut samples from their start and
 * their end, as MP3 and AAC files do. The outputs and the player library are the real ones.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CutSongOnADacTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private class Usb(private val plays: Boolean) : MixerPort {
        private val dac = Dac(3, "DAC")
        private var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac.takeIf { plays }
        override fun offered(dac: Dac) = listOf(DacFormat(RATE, 16, STEREO))
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            held = format
            return true
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    /** What every output received, one after the other. */
    private val received = mutableListOf<ByteArrayOutputStream>()

    private fun recorded(output: AudioOutput): AudioOutput {
        val bytes = ByteArrayOutputStream().also { received += it }
        return object : ForwardingAudioOutput(output) {
            override fun write(
                buffer: ByteBuffer,
                encodedAccessUnitCount: Int,
                presentationTimeUs: Long
            ): Boolean {
                val part = ByteArray(buffer.remaining())
                buffer.get(part)
                bytes.write(part)
                return true
            }
        }
    }

    private fun sink(dac: Boolean): AudioSink {
        val control = BitPerfectControl(Usb(dac)) { true }
        return PlatformOutputs(
            { control },
            {},
            object : BitPerfectOutputProvider.Events {},
            made = ::recorded
        ).build(context, false, false).also { it.play() }
    }

    /** The samples of a song of [frames], which no other song has. */
    private fun song(number: Int, frames: Int) =
        ByteArray(frames * FRAME) { ((it + number * 7) % 251 + 1).toByte() }

    private var timeUs = 0L

    /** Hands [song] to the sink, which cuts [delay] frames at its start, [padding] at its end. */
    private fun AudioSink.play(song: ByteArray, delay: Int, padding: Int) {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2).setSampleRate(RATE)
            .setEncoderDelay(delay).setEncoderPadding(padding).build()
        configure(AudioSink.AudioSinkConfig.Builder(format).build())
        handleDiscontinuity()
        song.asList().chunked(4_096).forEach { part ->
            val buffer = ByteBuffer.allocateDirect(part.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(part.toByteArray()).flip()
            take(buffer)
            timeUs += part.size / FRAME * 1_000_000L / RATE
        }
    }

    private fun AudioSink.take(buffer: ByteBuffer) {
        repeat(200) {
            if (handleBuffer(buffer, timeUs, 1)) return
            SystemClock.sleep(10)
        }
        error("The sink did not take the audio")
    }

    private fun AudioSink.end() {
        repeat(200) {
            playToEndOfStream()
            SystemClock.sleep(10)
        }
    }

    private fun ByteArray.cut(delay: Int, padding: Int) =
        copyOfRange(delay * FRAME, size - padding * FRAME)

    // Fixes: Fade-in at the start of some MP3 and AAC songs on Bit-perfect USB output
    // Fixes the kind (table): Fade-in at the start of some MP3 and AAC songs on Bit-perfect USB output
    @Test fun aNewOutputGetsSilenceAndThenTheSongWithItsCuts() {
        for ((delay, padding) in listOf(
            0 to 0,
            1_105 to 0,
            0 to 700,
            1_105 to 700,
            2_112 to 2_000
        )) {
            received.clear()
            val sink = sink(dac = true)
            val first = song(1, 12_000)
            val second = song(2, 9_000)
            sink.play(first, delay, padding)
            // The next song of the same format goes on in the same output, without a gap.
            sink.play(second, delay, padding)
            sink.end()
            val case = "cuts of $delay and $padding frames"
            assertEquals("$case: outputs", 1, received.size)
            assertArrayEquals(
                case,
                // The library keeps the end of the last song that it plays.
                ByteArray(LEAD) + first.cut(delay, padding) + second.cut(delay, 0),
                received.single().toByteArray()
            )
            sink.release()
        }
    }

    /** A move in a song opens a new output, and the library cuts nothing from the start then. */
    @Test fun aMoveInACutSongGetsSilenceAndAllOfTheAudioThatFollows() {
        val sink = sink(dac = true)
        val song = song(1, 24_000)
        sink.play(song.copyOfRange(0, 12_000 * FRAME), delay = 1_105, padding = 0)
        sink.flush()
        received.clear()
        val rest = song.copyOfRange(12_000 * FRAME, song.size)
        rest.asList().chunked(4_096).forEach { part ->
            val buffer = ByteBuffer.allocateDirect(part.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(part.toByteArray()).flip()
            repeat(200) { if (buffer.hasRemaining()) sink.handleBuffer(buffer, timeUs, 1) }
        }
        sink.end()
        assertArrayEquals(ByteArray(LEAD) + rest, received.single().toByteArray())
    }

    @Test fun anOutputThroughTheMixerGetsTheSongWithItsCutsAlone() {
        val sink = sink(dac = false)
        val song = song(1, 12_000)
        sink.play(song, delay = 1_105, padding = 700)
        sink.end()
        // The library fades the start of every output in, which the song through the mixer keeps.
        val cut = song.cut(1_105, 0)
        val got = received.single().toByteArray()
        assertEquals(cut.size, got.size)
        assertArrayEquals(cut.copyOfRange(LEAD, cut.size), got.copyOfRange(LEAD, got.size))
    }
}
