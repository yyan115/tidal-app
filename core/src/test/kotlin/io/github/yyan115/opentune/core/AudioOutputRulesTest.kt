package io.github.yyan115.opentune.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputRulesTest {
    private val stereo = 12
    private val mono = 4
    private val rates = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000)

    /** What DACs offer: every set of depths, at every run of rates from the lowest up to a highest one. */
    private val dacs: List<List<DacFormat>> =
        listOf(
            listOf(16),
            listOf(24),
            listOf(32),
            listOf(16, 24),
            listOf(16, 32),
            listOf(24, 32),
            listOf(16, 24, 32)
        )
            .flatMap { depths ->
                (1..rates.size).map { upTo ->
                    rates.take(upTo).flatMap { rate -> depths.map { DacFormat(rate, it, stereo) } }
                }
            } +
            listOf(emptyList())

    @Test fun everySongOnEveryDacGetsItsOwnRateAndEveryBitOrNothing() {
        var chosen = 0
        for (dac in dacs) {
            for (rate in rates + 22_050) {
                for (bits in listOf(16, 24)) {
                    for (channels in listOf(stereo, mono)) {
                        val format = DacChoice.choose(dac, rate, channels, bits)
                        val possible = dac.filter {
                            it.sampleRate == rate && it.channelMask == channels &&
                                it.bits >= bits
                        }
                        if (format ==
                            null
                        ) {
                            assertTrue(
                                "$rate/$bits was refused although the DAC offers $possible",
                                possible.isEmpty()
                            )
                            continue
                        }
                        chosen++
                        assertTrue("The format is one that the DAC offers", format in dac)
                        assertEquals(rate, format.sampleRate)
                        assertEquals(channels, format.channelMask)
                        assertTrue("No bit of the song is cut", format.bits >= bits)
                        assertEquals(
                            "The narrowest format that holds the song",
                            possible.minOf {
                                it.bits
                            },
                            format.bits
                        )
                    }
                }
            }
        }
        // Seven sets of depths, each at 36 runs of rates, hold a song of 16 bits. All but the set of 16 bits alone hold a song of 24 bits.
        assertEquals(7 * 36 + 6 * 36, chosen)
    }

    @Test fun aSongOf24BitsIsNeverSentAsFewer() {
        assertNull(DacChoice.choose(listOf(DacFormat(96_000, 16, stereo)), 96_000, stereo, 24))
    }

    private fun buffer(bytes: Int) = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun read(buffer: ByteBuffer, bits: Int): Int = if (bits ==
        32
    ) {
        buffer.int
    } else {
        (buffer.get().toInt() and 255) or
            ((buffer.get().toInt() and 255) shl 8) or
            (buffer.get().toInt() shl 16)
    }

    @Test fun every24BitSampleArrivesExactly() {
        val step = 4_096
        val source = buffer(step * 4)
        val packed = buffer(step * 3)
        val wide = buffer(step * 4)
        var wrong = 0
        for (start in -8_388_608 until 8_388_608 step step) {
            source.clear()
            packed.clear()
            wide.clear()
            // A decoder gives a 24-bit sample as a float of the sample over two to the power of 23.
            for (value in start until start + step) source.putFloat(value / 8_388_608f)
            source.flip()
            PcmConversion.floatToInteger(source, packed, step, 24)
            source.rewind()
            PcmConversion.floatToInteger(source, wide, step, 32)
            packed.flip()
            wide.flip()
            for (value in start until start + step) {
                if (read(packed, 24) !=
                    value
                ) {
                    wrong++
                }
                if (read(wide, 32) != value shl 8) wrong++
            }
        }
        assertEquals("Samples that changed", 0, wrong)
    }

    @Test fun every16BitSampleMovesToTheTopOfAWiderNumber() {
        val source = buffer(65_536 * 2)
        for (value in -32_768..32_767) source.putShort(value.toShort())
        for (bits in listOf(24, 32)) {
            val target = buffer(65_536 * 4)
            source.position(0)
            source.limit(65_536 * 2)
            PcmConversion.shortToInteger(source, target, 65_536, bits)
            target.flip()
            assertEquals(65_536 * bits / 8, target.limit())
            for (value in -32_768..32_767) assertEquals(value shl (bits - 16), read(target, bits))
        }
    }

    @Test fun aSampleAtTheLimitDoesNotWrapAround() {
        val source = buffer(8).apply {
            putFloat(1f)
            putFloat(-1.5f)
            flip()
        }
        val target = buffer(8)
        PcmConversion.floatToInteger(source, target, 2, 32)
        target.flip()
        assertEquals(Int.MAX_VALUE, target.int)
        assertEquals(Int.MIN_VALUE, target.int)
    }

    @Test fun anOutputThatStandsStillIsNoticedOnlyWhilePlaying() {
        val detector = StallDetector(5_000)
        detector.reset(0)
        detector.moved(0, 0)
        assertFalse(detector.stalled(playing = true, now = 4_999))
        detector.moved(5_000_000, 4_999)
        assertFalse("It moved", detector.stalled(true, 9_000))
        detector.moved(5_000_000, 9_000)
        assertTrue("The same position for five seconds", detector.stalled(true, 9_999))
        assertFalse("Paused", detector.stalled(false, 20_000))
        assertFalse("The wait starts over when it plays again", detector.stalled(true, 24_999))
        assertTrue(detector.stalled(true, 25_000))
    }

    /** The positions that an emulator reported, one a second, after its audio hardware was stopped. */
    @Test fun aStoppedOutputWhosePositionWandersIsNoticed() {
        val detector = StallDetector(5_000)
        detector.reset(0)
        val wandering =
            listOf(
                9_646_922L,
                9_350_057L,
                9_552_711L,
                9_883_990L,
                9_687_811L,
                9_405_635L,
                9_883_000L
            )
        wandering.forEachIndexed { second, position -> detector.moved(position, second * 1_000L) }
        assertTrue(detector.stalled(playing = true, now = 6_000))
    }

    @Test fun aSeekBackAndAPlayerThatPlaysSlowlyAreNotStopped() {
        val detector = StallDetector(5_000)
        detector.reset(0)
        detector.moved(60_000_000, 0)
        detector.moved(10_000_000, 4_000)
        assertFalse("A seek back", detector.stalled(true, 8_999))
        // Half speed moves a second of audio in every two seconds.
        detector.reset(9_000)
        for (second in 0..20) {
            detector.moved(10_000_000L + second * 500_000L, 9_000L + second * 1_000L)
            assertFalse(
                "Half speed at second $second",
                detector.stalled(
                    true,
                    9_000L + second * 1_000L
                )
            )
        }
    }

    @Test fun anOutputThatNeverReportsIsNoticed() {
        val detector = StallDetector(5_000)
        detector.reset(1_000)
        assertFalse(detector.stalled(true, 5_999))
        assertTrue(detector.stalled(true, 6_000))
    }

    @Test fun aSongGetsOneNewOutputAndThenPlaybackStops() {
        val policy = StallPolicy()
        assertEquals(StallPolicy.Action.RESTART, policy.stalled("a"))
        assertEquals(StallPolicy.Action.GIVE_UP, policy.stalled("a"))
        policy.songChanged()
        assertEquals(
            "The same song, played again later",
            StallPolicy.Action.RESTART,
            policy.stalled("a")
        )
        assertEquals(StallPolicy.Action.RESTART, policy.stalled("b"))
    }
}
