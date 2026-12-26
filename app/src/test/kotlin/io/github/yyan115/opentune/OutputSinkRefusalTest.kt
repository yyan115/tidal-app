package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val RATE = 96_000

/**
 * A song that would reach the device with fewer bits than it holds is offered to the owner of the
 * output before it starts, and a song that the owner turns down does not play. The owner turns it
 * down while a bit-perfect connection is asked for, which would carry the reduced song. The song
 * before it plays to its end first.
 */
@UnstableApi
class OutputSinkRefusalTest {
    private class Output : InvocationHandler {
        var configured = 0
        var buffers = 0
        var pending = false
        var toldToEnd = 0

        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            when (method.name) {
                "configure" -> configured++

                "hasPendingData" -> return pending

                "playToEndOfStream" -> toldToEnd++

                "handleBuffer" -> {
                    val buffer = args!![0] as ByteBuffer
                    buffer.position(buffer.limit())
                    buffers++
                    return true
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

    /** A phone that is [marked] failed the check of the 24-bit output. */
    private class Fixture(marked: Boolean, private val turnsDown: Boolean = true) {
        val float = Output()
        val integer = Output()

        /** The bits and the sample rate of every song that the owner was asked about. */
        val asked = mutableListOf<Pair<Int, Int>>()

        /** The encoding in which each of them would have reached the device. */
        val sent = mutableListOf<Int>()
        val reason = IllegalStateException("turned down")
        private val policy = OutputPolicyState().apply { if (marked) block("test") }
        val sink = OutputSink(
            proxy(float),
            proxy(integer),
            policy,
            refuse = { bits, format ->
                asked += bits to format.sampleRate
                sent += format.pcmEncoding
                reason.takeIf { turnsDown }
            }
        )

        private fun proxy(output: Output) = Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java),
            output
        ) as AudioSink

        /** The next song, of [sourceBits], which the decoder returns in [encoding]. */
        fun stream(sourceBits: Int?, encoding: Int, floatAsked: Boolean = false) {
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(encoding).setChannelCount(2).setSampleRate(RATE).build()
            sink.expectFloat(floatAsked)
            sink.expectSourceBits(sourceBits)
            sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        }

        fun buffer(): Boolean = sink.handleBuffer(ByteBuffer.allocateDirect(4_096), 0, 1)
        val configured get() = float.configured + integer.configured
    }

    // Fixes: 24-bit songs sent as 16-bit on Bit-perfect USB output on some phones
    @Test fun aSongOf24BitsThatAMarkedPhoneReturnsWith16IsTurnedDown() {
        val fixture = Fixture(marked = true)
        val error = assertThrows(AudioSink.ConfigurationException::class.java) {
            fixture.stream(24, C.ENCODING_PCM_16BIT)
        }
        assertSame("The player hears the reason", fixture.reason, error.cause)
        assertEquals(listOf(24 to RATE), fixture.asked)
        assertEquals("No output got the song", 0, fixture.configured)
    }

    @Test fun theSongBeforeItPlaysToItsEndFirst() {
        val fixture = Fixture(marked = true)
        fixture.stream(16, C.ENCODING_PCM_16BIT)
        assertTrue(fixture.buffer())
        fixture.integer.pending = true
        fixture.stream(24, C.ENCODING_PCM_16BIT)
        assertEquals("The output is told to play what it has", 1, fixture.integer.toldToEnd)
        assertFalse("No buffer of the next song is taken", fixture.buffer())
        fixture.integer.pending = false
        val error =
            assertThrows(AudioSink.InitializationException::class.java) { val _ = fixture.buffer() }
        assertSame("The player hears the reason", fixture.reason, error.cause?.cause)
        assertEquals("Only the first song was configured", 1, fixture.configured)
        assertEquals(
            "Only the buffer of the first song reached the output",
            1,
            fixture.integer.buffers
        )
    }

    @Test fun aSongThatTheOwnerDoesNotTurnDownPlaysWith16Bits() {
        val fixture = Fixture(marked = true, turnsDown = false)
        fixture.stream(24, C.ENCODING_PCM_16BIT)
        assertTrue(fixture.buffer())
        assertEquals(listOf(24 to RATE), fixture.asked)
        assertEquals(1, fixture.integer.configured)
        assertEquals(1, fixture.integer.buffers)
    }

    @Test fun aSongThatLosesNothingIsNotAskedAbout() {
        val marked = Fixture(marked = true)
        marked.stream(16, C.ENCODING_PCM_16BIT)
        marked.stream(null, C.ENCODING_PCM_16BIT)
        val sound = Fixture(marked = false)
        sound.stream(24, C.ENCODING_PCM_FLOAT, floatAsked = true)
        sound.stream(16, C.ENCODING_PCM_16BIT)
        assertEquals(emptyList<Pair<Int, Int>>(), marked.asked + sound.asked)
        assertEquals(4, marked.configured + sound.configured)
    }

    @Test fun aSongOfSeventeenBitsIsAskedAboutAndOneOfSixteenIsNot() {
        val seventeen = Fixture(marked = true)
        assertThrows(AudioSink.ConfigurationException::class.java) {
            seventeen.stream(17, C.ENCODING_PCM_16BIT)
        }
        assertEquals(listOf(17 to RATE), seventeen.asked)
        val sixteen = Fixture(marked = true)
        sixteen.stream(16, C.ENCODING_PCM_16BIT)
        assertEquals(emptyList<Pair<Int, Int>>(), sixteen.asked)
        assertEquals(1, sixteen.configured)
    }

    @Test fun aDecoderThatReturns16BitsForASongOf24IsAskedAboutOnAnyPhone() {
        val fixture = Fixture(marked = false)
        assertThrows(AudioSink.ConfigurationException::class.java) {
            fixture.stream(24, C.ENCODING_PCM_16BIT, floatAsked = true)
        }
        assertEquals(listOf(24 to RATE), fixture.asked)
    }

    @Test fun aFileOf24BitsThatNeedsNoDecoderIsTurnedDownOnAMarkedPhone() {
        // A WAV file reaches the output as it is, and the output of a marked phone carries 16 bits.
        val fixture = Fixture(marked = true)
        assertThrows(AudioSink.ConfigurationException::class.java) {
            fixture.stream(24, C.ENCODING_PCM_24BIT)
        }
        assertEquals(0, fixture.configured)
        assertEquals(listOf(C.ENCODING_PCM_16BIT), fixture.sent)
    }

    // Fixes: 32-bit songs sent as 24-bit on Bit-perfect USB output
    @Test fun aSongOfMoreThan24BitsThatComesAsFloatSamplesIsTurnedDown() {
        // Float samples hold 24 bits. A decoder returns them for a FLAC file, and a WAV file can
        // hold them.
        for (decoded in listOf(true, false)) {
            val fixture = Fixture(marked = false)
            assertThrows(AudioSink.ConfigurationException::class.java) {
                fixture.stream(32, C.ENCODING_PCM_FLOAT, floatAsked = decoded)
            }
            assertEquals(listOf(32 to RATE), fixture.asked)
            assertEquals(listOf(C.ENCODING_PCM_FLOAT), fixture.sent)
            assertEquals("No output got the song", 0, fixture.configured)
        }
    }

    @Test fun aSongOf64BitsIsTurnedDownOnAnyPhone() {
        // The float output takes its samples as they are and carries 24 bits of them. The output of
        // a marked phone carries 16.
        val double = C.ENCODING_PCM_DOUBLE
        for ((marked, sent) in listOf(false to double, true to C.ENCODING_PCM_16BIT)) {
            val fixture = Fixture(marked)
            assertThrows(AudioSink.ConfigurationException::class.java) {
                fixture.stream(64, double)
            }
            assertEquals(listOf(64 to RATE), fixture.asked)
            assertEquals("Marked $marked", listOf(sent), fixture.sent)
            assertEquals("No output got the song", 0, fixture.configured)
        }
    }

    @Test fun aSongOf32BitWholeNumbersKeepsThemUnlessThePhoneIsMarked() {
        for (encoding in listOf(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN)) {
            val sound = Fixture(marked = false)
            sound.stream(32, encoding)
            assertEquals(emptyList<Pair<Int, Int>>(), sound.asked)
            assertEquals(1, sound.float.configured)
            val marked = Fixture(marked = true)
            assertThrows(AudioSink.ConfigurationException::class.java) {
                marked.stream(32, encoding)
            }
            assertEquals(listOf(C.ENCODING_PCM_16BIT), marked.sent)
        }
    }
}
