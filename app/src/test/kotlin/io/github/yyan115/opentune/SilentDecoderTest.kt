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

    /**
     * An answer for the first audio of a song at the time zero, and then audio up to [us]. Gives
     * what the check says at [nowMs], and at the end of the song.
     */
    private fun stops(
        us: Long,
        nowMs: Long = 2_000,
        waits: Boolean = false,
        next: Boolean = false
    ): Pair<Boolean, Boolean> {
        decoder.started()
        val _ = decoder.isSilentAfter(0, round = 1)
        val _ = decoder.returned(0)
        if (next) decoder.anotherSong()
        val _ = decoder.isSilentAfter(us, round = 1)
        decoder.waits = waits
        return decoder.hasStopped(nowMs) to decoder.isSilentAtTheEnd()
    }

    @Test fun aDecoderThatStopsAnsweringInASongIsNoticed() {
        assertEquals("Nine and a half seconds", false to false, stops(9_500_000))
        assertEquals("A little more", true to true, stops(9_500_001))
        assertEquals("It did something just now", false to true, stops(60_000_000, nowMs = 1_999))
        assertEquals("The output takes no more", false to false, stops(60_000_000, waits = true))
        assertEquals("Only the song before", false to false, stops(60_000_000, next = true))
        decoder.started()
        val _ = decoder.returned(1_000_000_000_000)
        assertEquals("The decoder got no audio", false, decoder.hasStopped(60_000))
    }

    @Test fun aSongWithoutAnyAudioIsNoFaultOfTheDecoder() {
        decoder.started()
        assertEquals(false, decoder.isSilentAtTheEnd())
    }
}
