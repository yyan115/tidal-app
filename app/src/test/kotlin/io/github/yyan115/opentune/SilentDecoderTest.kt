package io.github.yyan115.opentune

import androidx.media3.common.MediaItem
import io.github.yyan115.opentune.playback.SilentDecoder
import io.github.yyan115.opentune.playback.SongsWithoutFloat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        assertEquals("Behind the start", 400_000L, decoder.returned(5_400_000))
        assertEquals("Only the first answer counts", null, decoder.returned(5_500_000))
        assertEquals(false, decoder.isSilentAfter(60_000_000) || decoder.isSilentAtTheEnd())
        assertEquals(true to true, after(60_000_000))
    }

    @Test fun aSongWithoutAnyAudioIsNoFaultOfTheDecoder() {
        decoder.started()
        assertEquals(false, decoder.isSilentAtTheEnd())
        assertEquals(0L, decoder.takenUs)
        assertEquals("Audio that no decoder got", null, decoder.returned(5_000_000))
    }

    private fun item(name: String) = MediaItem.Builder().setMediaId(name).build()

    /** A song of 10 seconds that was silent as float samples and sounds with 16 bits. */
    @Test fun onlyAudioFromTheFirstHalfTellsThatThePhoneHasNoFloatSamples() {
        val kind = SongsWithoutFloat.Kind("audio/flac", 96_000, 2, 24)
        val next = SongsWithoutFloat.Song(item("next"), kind)
        val other = next.copy(kind = kind.copy(sampleRate = 192_000))
        val seen = listOf(0L, 4_999_999L, 5_000_000L, 5_000_001L, 10_000_000L).associateWith {
            val songs = SongsWithoutFloat()
            val song = SongsWithoutFloat.Song(item("song"), kind)
            assertTrue("A second try", songs.silent(song, float = true, takenUs = 10_000_000))
            assertEquals("With 16 bits", false to true, songs.allows(song) to songs.allows(next))
            songs.answered(next, 0)
            assertTrue("Another song says nothing about it", songs.allows(next))
            songs.answered(song, it)
            assertTrue("A song of another kind", songs.allows(other))
            assertEquals("The song and the next one", songs.allows(song), songs.allows(next))
            songs.allows(next)
        }
        assertEquals(
            mapOf(
                0L to false,
                4_999_999L to false,
                5_000_000L to false,
                5_000_001L to true,
                10_000_000L to true
            ),
            seen
        )
    }

    @Test fun aSongThatIsSilentInBothFormsGetsNoThirdTry() {
        val songs = SongsWithoutFloat()
        val kind = SongsWithoutFloat.Kind("audio/flac", 48_000, 2, 32)
        val song = SongsWithoutFloat.Song(item("song"), kind)
        assertEquals(true, songs.silent(song, float = true, takenUs = 600_000))
        assertEquals(false, songs.silent(song, float = false, takenUs = 600_000))
        assertTrue("The next play begins with float samples again", songs.allows(song))
        // A decoder that was asked for 16 bits and still gives float samples makes no endless loop.
        assertEquals(true, songs.silent(song, float = true, takenUs = 600_000))
        assertEquals(false, songs.silent(song, float = true, takenUs = 600_000))
    }
}
