package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.data.FreezeWatch
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.NotificationNumber
import io.github.yyan115.opentune.playback.SourceDepth
import io.github.yyan115.opentune.playback.StreamGuard
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The limits of the player: how much audio a check needs, how many bytes a header needs, how long
 * the output waits. Each is tested with nothing, one, the limit itself and one above it.
 */
@UnstableApi
class LimitsPlaybackTest {
    // The check of the buffers of a decoder

    /**
     * Feeds buffers of a stream of 4 bytes per frame and a million frames per second. The buffer
     * with the number i holds the bytes of its place in [bytes] and starts i * [step]
     * microseconds into the stream.
     */
    private fun verdict(
        bytes: List<Int>,
        step: Long,
        samples: FloatArray? = null,
        isFloat: Boolean = false
    ): StreamGuard.Verdict {
        val guard = StreamGuard(frameBytes = 4, sampleRate = 1_000_000, isFloat = isFloat)
        var result: StreamGuard.Verdict = StreamGuard.Verdict.Pending
        bytes.forEachIndexed { index, size -> result = guard.add(size, index * step, samples) }
        return result
    }

    // At 4 bytes per microsecond, a buffer that covers 100,000 microseconds should hold 400,000.
    private fun ratios(vararg ratio: Double) = (ratio.toList() + 1.0).map { (it * 400_000).toInt() }

    private fun kind(verdict: StreamGuard.Verdict) = verdict::class.simpleName

    @Test fun aBufferHoldsEightyEightToOneHundredTwelvePercentOfTheBytesOfItsTime() {
        val rows = listOf(
            352_000 to "Ok",
            351_999 to "Mismatch",
            448_000 to "Ok",
            448_001 to "Mismatch",
            400_000 to "Ok",
            800_000 to "Mismatch"
        )
        for ((size, expected) in rows) {
            val result = verdict(listOf(size, size, size), 100_000)
            assertEquals("$size bytes", expected, kind(result))
        }
    }

    /** The decoder left such a block out. A block with a single byte in it holds samples. */
    @Test fun anEmptyBufferDecidesNothing() {
        val rows = listOf(0 to "Pending", 1 to "Mismatch", 100_000 to "Mismatch")
        for ((size, expected) in rows) {
            val result = verdict(listOf(size, size, size), 100_000)
            assertEquals("$size bytes", expected, kind(result))
        }
    }

    @Test fun twoStepsThatAgreeDecideAndOneStepDecidesNothing() {
        val table = listOf(
            listOf(1.0) to "Pending", listOf(2.0) to "Pending", listOf(1.0, 1.0) to "Ok",
            listOf(2.0, 2.0) to "Mismatch", listOf(2.0, 1.0) to "Pending",
            listOf(1.0, 2.0) to "Pending", listOf(2.0, 1.0, 1.0) to "Ok",
            listOf(1.0, 2.0, 2.0) to "Mismatch", listOf(1.0, 1.0, 2.0, 2.0, 2.0) to "Ok"
        )
        for ((steps, expected) in table) {
            assertEquals("$steps", expected, kind(verdict(ratios(*steps.toDoubleArray()), 100_000)))
        }
    }

    @Test fun aStepOfLessThanTwoMillisecondsIsNotCounted() {
        for (step in listOf(0L, 1L, 1_999L, 2_000L, 2_001L)) {
            val size = (step * 4 * 2).toInt()
            val result = verdict(listOf(size, size, size), step)
            assertEquals("$step µs", if (step >= 2_000) "Mismatch" else "Pending", kind(result))
        }
    }

    @Test fun aFloatSampleOfSixtyFourOrLessIsValid() {
        val rows = mapOf(
            0f to "Pending",
            64f to "Pending",
            -64f to "Pending",
            Math.nextUp(64f) to "Mismatch",
            Math.nextDown(-64f) to "Mismatch",
            Float.NaN to "Mismatch",
            Float.POSITIVE_INFINITY to "Mismatch",
            Float.NEGATIVE_INFINITY to "Mismatch"
        )
        for ((sample, expected) in rows) {
            val result = verdict(listOf(1_000), 100_000, floatArrayOf(sample), isFloat = true)
            assertEquals("$sample", expected, kind(result))
        }
        val loud = verdict(listOf(1_000), 100_000, floatArrayOf(65f), isFloat = false)
        assertEquals("A sample of whole numbers is not judged", "Pending", kind(loud))
    }

    // The depth of a file

    private fun streamInfo(bits: Int, rate: Int = 96_000) = ByteArray(34).also {
        it[10] = (rate shr 12).toByte()
        it[11] = (rate shr 4).toByte()
        it[12] = ((rate and 0xF) shl 4 or ((bits - 1) shr 4 and 1)).toByte()
        it[13] = (((bits - 1) and 0xF) shl 4).toByte()
    }

    private fun flacBits(data: ByteArray) =
        SourceDepth.bits(MimeTypes.AUDIO_FLAC, C.ENCODING_INVALID, listOf(data))

    @Test fun aFlacBlockOfThirtyFourBytesOrAMarkerAndAHeaderBeforeItIsRead() {
        val info = streamInfo(24)
        val marker = byteArrayOf(0x66, 0x4C, 0x61, 0x43, 0, 0, 0, 34)
        for (size in listOf(0, 1, 33)) assertNull("$size", flacBits(info.copyOf(size)))
        assertEquals(24, flacBits(info))
        assertNull("35", flacBits(info + 0.toByte()))
        for (size in listOf(41, 42, 43)) {
            val data = marker + info
            val padded = data.copyOf(size)
            assertEquals("marker, $size bytes", if (size >= 42) 24 else null, flacBits(padded))
        }
        assertNull("42 bytes without the marker", flacBits(ByteArray(8) + info))
        assertEquals(96_000, SourceDepth.sampleRate(MimeTypes.AUDIO_FLAC, 0, listOf(info)))
        assertEquals(44_100, SourceDepth.sampleRate(MimeTypes.AUDIO_FLAC, 44_100, listOf()))
    }

    @Test fun aSongOfMoreThanSixteenBitsIsHighResolution() {
        for (bits in listOf(8, 15, 16, 17, 24, 32)) {
            val high = SourceDepth.isHighResolution(
                MimeTypes.AUDIO_FLAC,
                C.ENCODING_INVALID,
                listOf(streamInfo(bits))
            )
            assertEquals("$bits bits", bits > 16, high)
        }
    }

    @Test fun anAlacCookieNeedsTwentyFourBytes() {
        for (size in edges(24) + 23) {
            val cookie = ByteArray(size).also { if (size > 5) it[5] = 24 }
            val bits = SourceDepth.bits(MimeTypes.AUDIO_ALAC, C.ENCODING_INVALID, listOf(cookie))
            assertEquals("$size bytes", if (size >= 24) 24 else null, bits)
        }
    }

    // The number of the notification

    @Test fun theNotificationNumbersGoThroughOneHundredAndStartAgain() {
        for (changes in listOf(0, 1, 99, 100, 101)) {
            val number = NotificationNumber()
            repeat(changes) { number.next() }
            assertEquals(
                "$changes changes",
                NotificationNumber.FIRST + changes % 100,
                number.current
            )
        }
        assertEquals(NotificationNumber.FIRST + 99, NotificationNumber.LAST)
    }

    // The place of a freeze

    @Test fun theMainThreadIsNamedByItsTopFortyFrames() {
        assertEquals(2_000L, FreezeWatch.LIMIT_MS)
        for (frames in edges(40)) {
            val stack = Array(frames) { StackTraceElement("a.B", "m$it", "B.kt", it + 1) }
            val place = FreezeWatch.place(stack)
            if (frames == 0) {
                assertEquals("no stack", place)
            } else {
                assertEquals("$frames frames", minOf(frames, 40), place.split(" < ").size)
            }
        }
    }

    // The wait for the outputs of earlier songs

    private val dac = Dac(3, "DAC")
    private val noFormats = object : MixerPort {
        override fun connected() = listOf(dac)
        override fun playing() = dac
        override fun offered(dac: Dac) = emptyList<DacFormat>()
        override fun prefer(dac: Dac, format: DacFormat) = false
        override fun preferred(dac: Dac): DacFormat? = null
        override fun clear(dac: Dac) {}
    }

    /** What the wait reported, or null when it had nothing to wait for. */
    private fun heard(limitMs: Long?, pendingFor: Int?): Pair<Long, Boolean>? {
        var asked = 0
        var heard: Pair<Long, Boolean>? = null
        val base = Proxy.newProxyInstance(
            AudioOutputProvider::class.java.classLoader,
            arrayOf(AudioOutputProvider::class.java)
        ) { _, method, _ ->
            if (method.name ==
                "hasPendingReleases"
            ) {
                pendingFor == null || asked++ < pendingFor
            } else {
                null
            }
        } as AudioOutputProvider
        val events = object : BitPerfectOutputProvider.Events {
            override fun releasesAwaited(ms: Long, released: Boolean) {
                heard = ms to released
            }
        }
        val control = { BitPerfectControl(noFormats) { true } }
        val provider = if (limitMs == null) {
            BitPerfectOutputProvider(base, control, {}, events)
        } else {
            BitPerfectOutputProvider(base, control, {}, events, limitMs)
        }
        val config = AudioOutputProvider.OutputConfig.Builder().setEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(44_100).setChannelMask(12).setBufferSize(19_200).build()
        try {
            provider.getAudioOutput(config)
        } catch (expected: AudioOutputProvider.InitializationException) {
            // No format of the device holds the song, which ends the request after the wait.
        }
        return heard
    }

    @Test fun theOutputWaitsForEarlierOutputsNoLongerThanItsLimit() {
        assertNull("nothing is pending", heard(50, 0))
        for (limit in listOf(0L, 1L, 50L)) {
            val result = heard(limit, null)
            assertNotNull(result)
            val (waited, released) = result!!
            assertFalse("limit $limit", released)
            assertTrue(
                "$waited ms for a limit of $limit",
                waited >= limit && waited < limit + 1_000
            )
        }
        val (waited, released) = heard(1_000, 3)!!
        assertTrue("released after a few polls, in $waited ms", released && waited < 1_000)
    }

    @Test fun theOutputWaitsOneSecondByDefault() {
        val (waited, released) = heard(null, null)!!
        assertFalse(released)
        assertTrue("$waited ms", waited in 1_000..2_500)
    }
}
