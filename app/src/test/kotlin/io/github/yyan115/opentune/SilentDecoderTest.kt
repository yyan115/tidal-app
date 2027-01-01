package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.SilentDecoder
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a decoder that returns nothing counts as one that never will. */
class SilentDecoderTest {
    private val decoder = SilentDecoder()

    /** A round of the player in which the decoder gets the audio at [us], at [nowMs]. */
    private fun round(vararg us: Long, nowMs: Long = 0) {
        decoder.newRound()
        us.forEach { decoder.got(it, nowMs) }
    }

    /**
     * What the check says after audio of [length], in microseconds, that began at five seconds. The
     * last of it reaches the decoder in a later round of the player than the first, and the player
     * asks for the answers once more behind it.
     */
    private fun after(length: Long): Pair<Boolean, Boolean> {
        decoder.started()
        round(5_000_000)
        round(5_000_000 + length)
        round()
        return decoder.isSilent(500) to decoder.isSilentAtTheEnd()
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

    // The decoder of Android 10 frees the input of a damaged block at once, and the whole rest of
    // a song went to it in the round in which its answer for the good block was still on its way.
    // A decoder of very long blocks is still busy with its first one after a few rounds.
    @Test fun theAudioOfARoundCountsOnceItsAnswersAreTakenAndTheFirstHadHalfASecond() {
        round(0, 5_000_000, 11_000_000, 60_000_000)
        assertEquals("In the same round", false, decoder.isSilent(60_000))
        round()
        val asked = listOf(499L, 500L).map(decoder::isSilent)
        assertEquals(listOf(false, true), asked)
        decoder.started()
        round(0)
        round(11_000_000, nowMs = 5_000)
        val _ = decoder.returned()
        round()
        assertEquals("The answer came", false, decoder.isSilent(60_000))
    }

    @Test fun anAnswerForLateAudioWithoutOneBeforeItSaysThatThereIsNone() {
        assertEquals("No audio yet", false, decoder.isSilentUpTo(60_000_000))
        round(5_000_000)
        val upTo = listOf(5_000_000L, 15_000_000L, 15_000_001L).map(decoder::isSilentUpTo)
        assertEquals(listOf(false, false, true), upTo)
        val _ = decoder.returned()
        assertEquals("One block held audio", false, decoder.isSilentUpTo(60_000_000))
    }

    @Test fun oneAnswerIsEnoughUntilTheDecoderStartsAgain() {
        val _ = after(1_000_000)
        val _ = decoder.returned()
        round(60_000_000)
        round()
        assertEquals(false, decoder.isSilent(60_000) || decoder.isSilentAtTheEnd())
        assertEquals(true to true, after(60_000_000))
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
        round(0)
        val _ = decoder.returned(0)
        if (next) decoder.anotherSong()
        round(us)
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
