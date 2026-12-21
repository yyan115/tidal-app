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
import org.junit.Test

/**
 * The check of the first buffers of a decoder reads 512 samples of each buffer. A bad sample at the
 * 512th place of the buffer is seen, and one at the 513th is not.
 */
@UnstableApi
class OutputSinkLimitTest {
    private fun sink() = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader,
        arrayOf(AudioSink::class.java)
    ) { _, method, _ ->
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            else -> null
        }
    } as AudioSink

    private fun blocked(badPlace: Int?, channels: Int = 2): Boolean {
        val policy = OutputPolicyState()
        val output = OutputSink(sink(), sink(), policy)
        output.expectFloat(true)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT).setChannelCount(channels).setSampleRate(96_000)
            .build()
        output.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        val samples = 1_024
        val buffer = ByteBuffer.allocate(samples * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (place in 0 until samples) buffer.putFloat(if (place == badPlace) Float.NaN else 0.1f)
        buffer.flip()
        output.handleBuffer(buffer, 0, 1)
        return !policy.floatAllowed
    }

    @Test fun aBadSampleAtThePlaceFiveHundredTwelveIsSeenAndOneAfterItIsNot() {
        assertEquals("no bad sample", false, blocked(null))
        val seen = mapOf(0 to true, 1 to true, 510 to true, 511 to true, 512 to false, 513 to false)
        for ((place, isSeen) in seen) {
            assertEquals("bad sample at place $place", isSeen, blocked(place))
        }
    }

    @Test fun aStreamWithoutAChannelCountIsCheckedAsOneChannel() {
        for (channels in listOf(0, 1)) assertEquals("$channels", false, blocked(null, channels))
    }
}
