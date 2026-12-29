package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.SilentDecoder
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a decoder that returns nothing counts as one that never will. */
class SilentDecoderTest {
    private val decoder = SilentDecoder()

    /**
     * What the check says after audio of [length], in microseconds, that began at five seconds. The
     * last of it reaches the decoder in a later round of the player than the first.
     */
    private fun after(length: Long): Pair<Boolean, Boolean> {
        decoder.started()
        val _ = decoder.isSilentAfter(5_000_000, round = 1)
        return decoder.isSilentAfter(5_000_000 + length, round = 2) to decoder.isSilentAtTheEnd()
    }

    @Test fun aDecoderHasTenSecondsForItsFirstAnswerAndHalfASecondAtTheEndOfASong() {
        val seen = listOf(0L, 1L, 499_999L, 500_000L, 500_001L, 10_000_000L, 10_000_001L)
            .associateWith(::after)
        assertEquals(
            mapOf(
                0L to (false to false),
                1L to (false to false),
                499_999L to (false to false),
                500_000L to (false to true),
                500_001L to (false to true),
                10_000_000L to (false to true),
                10_000_001L to (true to true)
            ),
            seen
        )
    }

    @Test fun oneAnswerIsEnoughUntilTheDecoderStartsAgain() {
        val _ = after(1_000_000)
        val _ = decoder.returned()
        assertEquals(false, decoder.isSilentAfter(60_000_000, 3) || decoder.isSilentAtTheEnd())
        assertEquals(true to true, after(60_000_000))
    }

    /** The player hands a decoder all the blocks that it takes before it asks for an answer. */
    @Test fun nothingCountsAgainstADecoderInTheRoundOfItsFirstAudio() {
        val seen = listOf(0L, 60_000_000L).map { decoder.isSilentAfter(it, round = 7) }
        assertEquals(listOf(false, false), seen)
        assertEquals("The round after it", true, decoder.isSilentAfter(61_000_000, round = 8))
    }

    @Test fun aSongWithoutAnyAudioIsNoFaultOfTheDecoder() {
        decoder.started()
        assertEquals(false, decoder.isSilentAtTheEnd())
    }
}
