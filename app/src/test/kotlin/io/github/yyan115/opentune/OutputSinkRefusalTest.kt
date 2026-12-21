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
 * A song of more than 16 bits that would reach the device with 16 is offered to the owner of the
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
        val reason = IllegalStateException("turned down")
        private val policy = OutputPolicyState().apply { if (marked) block("test") }
        val sink = OutputSink(
            proxy(float),
            proxy(integer),
            policy,
            refuse = { bits, format ->
                asked += bits to format.sampleRate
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
        val error = assertThrows(AudioSink.InitializationException::class.java) { fixture.buffer() }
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
    }
}
