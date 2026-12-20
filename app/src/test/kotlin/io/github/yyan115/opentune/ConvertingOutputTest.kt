package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import io.github.yyan115.opentune.core.PcmConversion
import io.github.yyan115.opentune.playback.ConvertingOutput
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The output that writes wider whole numbers: the device may take a buffer in pieces of any size, and not one sample may be lost or repeated. */
@UnstableApi
class ConvertingOutputTest {
    /** An output that takes at most [piece] bytes of a buffer at a time and keeps them. */
    private fun device(taken: ByteArrayOutputStream, piece: () -> Int): AudioOutput =
        Proxy.newProxyInstance(
            AudioOutput::class.java.classLoader,
            arrayOf(AudioOutput::class.java)
        ) {
                _,
                method,
                args
            ->
            if (method.name == "write") {
                val buffer = args[0] as ByteBuffer
                val bytes = ByteArray(minOf(piece(), buffer.remaining()))
                buffer.get(bytes)
                taken.write(bytes)
                !buffer.hasRemaining()
            } else {
                null
            }
        } as AudioOutput

    private fun check(from: Int, to: Int, piece: () -> Int) {
        val channels = 2
        val frames = 1_000
        val inBytes = if (from == C.ENCODING_PCM_FLOAT) 4 else 2
        val source = ByteBuffer.allocateDirect(
            frames * channels * inBytes
        ).order(ByteOrder.nativeOrder())
        repeat(frames * channels) {
            if (from ==
                C.ENCODING_PCM_FLOAT
            ) {
                source.putFloat((it - 1_000) / 8_388_608f)
            } else {
                source.putShort(
                    (
                        it -
                            1_000
                        ).toShort()
                )
            }
        }
        source.flip()
        val bits = if (to == C.ENCODING_PCM_24BIT) 24 else 32
        val expected = ByteBuffer.allocate(
            frames * channels * bits / 8
        ).order(ByteOrder.nativeOrder())
        if (from ==
            C.ENCODING_PCM_FLOAT
        ) {
            PcmConversion.floatToInteger(
                source.duplicate().order(ByteOrder.nativeOrder()),
                expected,
                frames * channels,
                bits
            )
        } else {
            PcmConversion.shortToInteger(
                source.duplicate().order(ByteOrder.nativeOrder()),
                expected,
                frames * channels,
                bits
            )
        }

        val taken = ByteArrayOutputStream()
        val output = ConvertingOutput(device(taken, piece), from, to, channels)
        var calls = 0
        while (!output.write(source, 0, 0)) {
            assertTrue(
                "The caller is told only about whole frames",
                source.position() % (channels * inBytes) == 0
            )
            assertTrue(
                "The caller is not told about more than the device took",
                source.position() / (channels * inBytes) <= taken.size() / (channels * bits / 8)
            )
            assertTrue("The write ends", ++calls < 100_000)
        }
        assertEquals(source.limit(), source.position())
        assertArrayEquals(expected.array(), taken.toByteArray())
    }

    @Test fun everySampleArrivesOnceWhateverTheDeviceTakesAtATime() {
        for (from in listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)) {
            for (to in listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)) {
                check(from, to) { Int.MAX_VALUE }
                for (size in listOf(1, 5, 6, 7, 64, 4_095)) check(from, to) { size }
                var turn = 0
                check(from, to) {
                    turn++
                    if (turn % 3 == 0) 0 else 17
                }
            }
        }
    }
}
