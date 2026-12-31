package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import io.github.yyan115.opentune.playback.LeadInSink
import io.github.yyan115.opentune.playback.OpenedOutputs
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The silence before the first audio of a new bit-perfect output. Checked with an output that
 * writes down what it gets and opens its output for an empty buffer, as the output of the player
 * library does.
 */
@UnstableApi
class LeadInSinkTest {
    private class Got(val what: String, val bytes: ByteArray, val timeUs: Long, val buffer: Any?)

    private class Library(private val opened: OpenedOutputs) : InvocationHandler {
        val got = mutableListOf<Got>()

        /** The samples to cut from the start of each stream that was set up. */
        val cuts = mutableListOf<Int>()

        /** What the next empty buffer opens: a bit-perfect output, another output, or nothing. */
        var opens: Boolean? = null
        var ready = true

        /** How many bytes of the next buffers with audio are taken. Null takes them whole. */
        var takes: Int? = null

        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            when (method.name) {
                "configure" ->
                    cuts += (args!![0] as AudioSink.AudioSinkConfig).format.encoderDelay

                "handleDiscontinuity", "flush", "reset" ->
                    got +=
                        Got(method.name, ByteArray(0), 0, null)

                "handleBuffer" -> {
                    val buffer = args!![0] as ByteBuffer
                    val timeUs = args[1] as Long
                    if (!buffer.hasRemaining()) {
                        got += Got("empty", ByteArray(0), timeUs, buffer)
                        if (!ready) return false
                        opens?.let(opened::opened)
                        opens = null
                        return true
                    }
                    val size = takes ?: buffer.remaining()
                    got += Got("audio", ByteArray(size).also { buffer.get(it) }, timeUs, buffer)
                    return !buffer.hasRemaining()
                }
            }
            return when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        }
    }

    private class Fixture {
        val opened = OpenedOutputs()
        val library = Library(opened)
        val sink = LeadInSink(
            Proxy.newProxyInstance(
                AudioSink::class.java.classLoader,
                arrayOf(AudioSink::class.java),
                library
            ) as AudioSink,
            opened
        )

        fun song(encoding: Int = C.ENCODING_PCM_16BIT, rate: Int = 48_000, delay: Int = 0) {
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(encoding).setChannelCount(2).setSampleRate(rate)
                .setEncoderDelay(delay).build()
            sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        }

        fun what() = library.got.map { it.what }
    }

    private fun audio(bytes: Int = 4_096): ByteBuffer =
        ByteBuffer.wrap(ByteArray(bytes) { (it % 251 + 1).toByte() }).order(ByteOrder.LITTLE_ENDIAN)

    // Fixes: Fade-in at the start of a song on Bit-perfect USB output
    @Test fun aNewBitPerfectOutputGetsSilenceBeforeItsFirstAudio() {
        val f = Fixture()
        f.song()
        f.library.opens = true
        val first = audio()
        assertTrue(f.sink.handleBuffer(first, START_US, 1))
        assertEquals(listOf("empty", "handleDiscontinuity", "audio", "audio"), f.what())
        val (empty, _, silence, song) = f.library.got
        assertEquals("The output is set up for the time of the song", START_US, empty.timeUs)
        // 20 ms of 48 kHz are 960 frames, of two samples of two bytes each.
        assertEquals(960 * 4, silence.bytes.size)
        assertTrue("The silence is zeros", silence.bytes.all { it == 0.toByte() })
        assertEquals("The silence is before the song", START_US - 20_000, silence.timeUs)
        assertSame(first, song.buffer)
        assertEquals(START_US, song.timeUs)
        // The next buffer of the same output goes on alone.
        f.library.got.clear()
        assertTrue(f.sink.handleBuffer(audio(), START_US + 21_333, 1))
        assertEquals(listOf("empty", "audio"), f.what())
    }

    @Test fun theSilenceLastsAsLongAsTheFadeAtEveryRate() {
        for (rate in listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            val f = Fixture()
            f.song(C.ENCODING_PCM_FLOAT, rate)
            f.library.opens = true
            f.sink.handleBuffer(audio(), START_US, 1)
            val silence = f.library.got.first { it.what == "audio" }
            assertEquals("$rate Hz", rate / 50 * 8, silence.bytes.size)
        }
    }

    @Test fun silenceOfEightBitSamplesIsTheMiddleValue() {
        val f = Fixture()
        f.song(C.ENCODING_PCM_8BIT)
        f.library.opens = true
        f.sink.handleBuffer(audio(), START_US, 1)
        val silence = f.library.got.first { it.what == "audio" }
        assertEquals(960 * 2, silence.bytes.size)
        assertTrue(silence.bytes.all { it == 0x80.toByte() })
    }

    @Test fun anOutputThroughTheMixerGetsNoSilence() {
        val f = Fixture()
        f.song()
        f.library.opens = false
        assertTrue(f.sink.handleBuffer(audio(), START_US, 1))
        assertEquals(listOf("empty", "audio"), f.what())
    }

    @Test fun anOutputThatGoesOnWithTheNextSongGetsNoSilence() {
        val f = Fixture()
        f.song()
        f.library.opens = true
        f.sink.handleBuffer(audio(), START_US, 1)
        f.library.got.clear()
        // The next song has the same format, and the library keeps its output.
        f.song()
        assertTrue(f.sink.handleBuffer(audio(), START_US + 21_333, 1))
        assertEquals(listOf("empty", "audio"), f.what())
    }

    @Test fun theAudioWaitsUntilTheOutputIsSetUp() {
        val f = Fixture()
        f.song()
        f.library.ready = false
        f.library.opens = true
        val first = audio()
        assertFalse(f.sink.handleBuffer(first, START_US, 1))
        assertEquals(listOf("empty"), f.what())
        assertEquals("Nothing of the audio was taken", 4_096, first.remaining())
        f.library.ready = true
        assertTrue(f.sink.handleBuffer(first, START_US, 1))
        assertEquals(listOf("empty", "empty", "handleDiscontinuity", "audio", "audio"), f.what())
    }

    @Test fun silenceThatIsNotTakenWholeIsOfferedAgainBeforeTheAudio() {
        val f = Fixture()
        f.song()
        f.library.opens = true
        f.library.takes = 1_000
        val first = audio()
        assertFalse(f.sink.handleBuffer(first, START_US, 1))
        assertEquals(4_096, first.remaining())
        f.library.takes = null
        assertTrue(f.sink.handleBuffer(first, START_US, 1))
        // The library accepts only the buffer that it holds, so no empty one goes in between.
        assertEquals(listOf("empty", "handleDiscontinuity", "audio", "audio", "audio"), f.what())
        val (part, rest, song) = f.library.got.drop(2)
        assertSame("The same silence goes on", part.buffer, rest.buffer)
        assertEquals(960 * 4, part.bytes.size + rest.bytes.size)
        assertSame(first, song.buffer)
    }

    @Test fun audioThatIsNotTakenWholeIsOfferedAgainAlone() {
        val f = Fixture()
        f.song()
        f.library.opens = false
        f.library.takes = 1_000
        val first = audio()
        assertFalse(f.sink.handleBuffer(first, START_US, 1))
        f.library.takes = null
        f.library.got.clear()
        assertTrue(f.sink.handleBuffer(first, START_US, 1))
        assertEquals(listOf("audio"), f.what())
    }

    @Test fun theOutputAfterASeekGetsSilenceAgain() {
        val f = Fixture()
        f.song()
        f.library.opens = true
        f.sink.handleBuffer(audio(), START_US, 1)
        f.sink.flush()
        f.library.got.clear()
        f.library.opens = true
        assertTrue(f.sink.handleBuffer(audio(), START_US + 5_000_000, 1))
        assertEquals(listOf("empty", "handleDiscontinuity", "audio", "audio"), f.what())
        assertEquals(START_US + 5_000_000 - 20_000, f.library.got[2].timeUs)
    }

    @Test fun aSeekDropsSilenceThatWasNotTaken() {
        val f = Fixture()
        f.song()
        f.library.opens = true
        f.library.takes = 1_000
        assertFalse(f.sink.handleBuffer(audio(), START_US, 1))
        f.sink.flush()
        f.library.takes = null
        f.library.got.clear()
        f.library.opens = false
        assertTrue(f.sink.handleBuffer(audio(), START_US, 1))
        assertEquals(listOf("empty", "audio"), f.what())
    }

    @Test fun aSongWithSamplesToCutIsSetUpWithoutTheCutForItsSilence() {
        val f = Fixture()
        f.song(delay = 576)
        f.library.opens = true
        assertTrue(f.sink.handleBuffer(audio(), START_US, 1))
        assertEquals(listOf("empty", "handleDiscontinuity", "audio", "audio"), f.what())
        // The stream with its cut, without it for the silence, and with it for the song.
        assertEquals(listOf(576, 0, 576), f.library.cuts)
    }

    @Test fun anOutputThatOpenedForEarlierAudioGetsNoSilenceLater() {
        val f = Fixture()
        f.song()
        f.library.opens = false
        f.sink.handleBuffer(audio(), START_US, 1)
        // The library opened a bit-perfect output on its own account, for audio that it holds.
        f.opened.opened(true)
        f.library.got.clear()
        assertTrue(f.sink.handleBuffer(audio(), START_US + 21_333, 1))
        assertEquals(listOf("empty", "audio"), f.what())
    }

    private companion object {
        // The times of the player start far from zero.
        const val START_US = 1_000_000_000_000L
    }
}
