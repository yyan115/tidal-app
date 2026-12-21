package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * A stream whose check failed is dropped, and the phone is marked for 16 bits. A flush, which the
 * player sends at a seek, ends the dropping, while the decoder that returned the wrong buffers is
 * still the same. What it returns next reaches the float output.
 */
@UnstableApi
class OutputSinkFlushAfterFailedCheckTest {
    private val delivered = mutableListOf<Int>()
    private val deliveredAsIntegers = mutableListOf<Int>()

    private fun output(record: MutableList<Int>) = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader,
        arrayOf(AudioSink::class.java)
    ) { _, method, args ->
        if (method.name == "handleBuffer") {
            val buffer = args[0] as ByteBuffer
            record += buffer.remaining()
            buffer.position(buffer.limit())
            return@newProxyInstance true
        }
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            else -> null
        }
    } as AudioSink

    private val policy = OutputPolicyState()
    private val sink = OutputSink(output(delivered), output(deliveredAsIntegers), policy)

    private fun buffer(bytes: Int) = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun lyingStream() {
        // A decoder that returns float samples, 8 bytes a frame, for a stream that says 16 bits.
        sink.expectFloat(true)
        sink.configure(
            AudioSink.AudioSinkConfig.Builder(
                Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2).setSampleRate(16_000)
                    .build()
            ).build()
        )
        for (i in 0 until 3) sink.handleBuffer(buffer(512), i * 4_000L, 1)
    }

    // Fixes: Loud, distorted and fast sound after a seek on some phones
    @Test fun whatTheSameDecoderReturnsAfterASeekIsStillDropped() {
        lyingStream()
        assertFalse(policy.floatAllowed)
        assertEquals(emptyList<Int>(), delivered)
        sink.flush()
        for (i in 3 until 6) sink.handleBuffer(buffer(512), i * 4_000L, 1)
        sink.playToEndOfStream()
        assertEquals("Buffers that reached the float output", emptyList<Int>(), delivered)
    }

    @Test fun theStreamAfterTheFailedOneIsHeardOnTheOutputOfSixteenBits() {
        lyingStream()
        sink.flush()
        // The player starts the song again, and the renderer asks for no float samples any more.
        sink.expectFloat(false)
        sink.configure(
            AudioSink.AudioSinkConfig.Builder(
                Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2).setSampleRate(16_000)
                    .build()
            ).build()
        )
        for (i in 0 until 3) sink.handleBuffer(buffer(256), i * 4_000L, 1)
        sink.playToEndOfStream()
        assertEquals(emptyList<Int>(), delivered)
        assertEquals(listOf(256, 256, 256), deliveredAsIntegers)
    }
}
