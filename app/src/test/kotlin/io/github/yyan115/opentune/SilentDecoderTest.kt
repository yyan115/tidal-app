package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.SilentDecoder
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a decoder that returns nothing counts as one that never will. */
class SilentDecoderTest {
    private val decoder = SilentDecoder()

    /** What the check says after audio of [length], in microseconds, that began at five seconds. */
    private fun after(length: Long): Pair<Boolean, Boolean> {
        decoder.started()
        val _ = decoder.isSilentAfter(5_000_000)
        return decoder.isSilentAfter(5_000_000 + length) to decoder.isSilentAtTheEnd()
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
        decoder.returned()
        assertEquals(false, decoder.isSilentAfter(60_000_000) || decoder.isSilentAtTheEnd())
        assertEquals(true to true, after(60_000_000))
    }

    @Test fun aSongWithoutAnyAudioIsNoFaultOfTheDecoder() {
        decoder.started()
        assertEquals(false, decoder.isSilentAtTheEnd())
    }
}
