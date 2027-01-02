package io.github.yyan115.opentune

import io.github.yyan115.opentune.LongPlayRules.Change
import io.github.yyan115.opentune.LongPlayRules.Silence
import io.github.yyan115.opentune.LongPlayRules.Stop
import org.junit.Assert.assertEquals
import org.junit.Test

/** The rules of the long play run fail for each way in which a run can break them. */
class LongPlayRulesTest {
    private val song = 30_000L

    // The first sound comes at 1000 ms, and each song ends a song length after the one before.
    private val first = 1_000L

    private fun end(index: Int, automatic: Boolean = true, shift: Long = 0) =
        Change(index, index + 1, first + (index + 1) * song + shift, automatic)

    private fun songs(vararg changes: Change) = LongPlayRules.songs(changes.toList(), song, first)

    @Test fun songsThatEndOneAfterTheOtherAfterTheirLengthKeepTheRule() {
        assertEquals(emptyList<String>(), songs(end(0), end(1), end(2), end(3)))
        // Every song plays 900 ms longer than its length, as with a short wait for the next one.
        val slower = (0..3).map { end(it, shift = (it + 1) * 900L) }
        assertEquals(emptyList<String>(), songs(*slower.toTypedArray()))
    }

    @Test fun aSongThatIsLeftOutOrPlayedTwiceBreaksTheOrder() {
        val left = songs(end(0), Change(2, 3, first + 2 * song, true), end(2))
        assertEquals(
            listOf(
                "Change 2: song 2 should end and song 3 should start, " +
                    "but song 3 ended and song 4 started"
            ),
            left
        )
        assertEquals(1, songs(end(0), end(1), Change(1, 2, first + 3 * song, true)).size)
    }

    @Test fun aSongThatTheListenerOrTheAppSkippedBreaksTheRuleWhateverItsTime() {
        // The second song is left after 12 s, and the third plays its length from there.
        val left = first + song + 12_000
        val skipped = songs(end(0), Change(1, 2, left, false), Change(2, 3, left + song, true))
        assertEquals(
            listOf("Song 2 was left after 12000 ms of 30000 ms by a skip or a seek"),
            skipped
        )
        // A seek at the end of the song is still a seek.
        assertEquals(1, songs(end(0, automatic = false), end(1)).size)
    }

    @Test fun aSongThatPlayedTooShortOrTooLongBreaksTheRule() {
        fun one(played: Long) = songs(Change(0, 1, first + played, true))
        assertEquals(emptyList<String>(), one(song - 1_000))
        assertEquals(listOf("Song 1 played for 28999 ms, and it lasts 30000 ms"), one(song - 1_001))
        assertEquals(emptyList<String>(), one(song + 2_000))
        assertEquals(listOf("Song 1 played for 32001 ms, and it lasts 30000 ms"), one(song + 2_001))
    }

    @Test fun everyBrokenSongIsNamedAndTheOthersAreNot() {
        // Song 2 ends 3 s after song 1, and song 4 is left by a skip. The others play their length.
        val short = -27_000L
        val broken =
            songs(end(0), end(1, shift = short), end(2, shift = short), end(3, false, short))
        assertEquals(
            listOf("Song 2", "Song 4"),
            broken.map { it.substringBefore(" played").substringBefore(" was") }
        )
    }

    @Test fun aStopOfThePhoneIsNeitherTimeOfASongNorSilence() {
        // The phone stands for 3 s in the second song, which ends that much later.
        val stop = listOf(Stop(first + song + 5_000, first + song + 8_000))
        val later = listOf(end(0), end(1, shift = 3_000), end(2, shift = 3_000))
        assertEquals(emptyList<String>(), LongPlayRules.songs(later, song, first, stop))
        assertEquals(1, LongPlayRules.songs(later, song, first).size)
        // A stop in another song excuses nothing.
        val elsewhere = listOf(Stop(first + 5_000, first + 8_000))
        assertEquals(1, LongPlayRules.songs(later, song, first, elsewhere).size)
        // The phone stands while the first song ends, and its report comes 3 s late. The first
        // song then seems 3 s long, and the second one, which ends in time, 3 s short.
        val held = listOf(Stop(first + song, first + song + 3_000))
        val changes = listOf(end(0, shift = 3_000), end(1))
        assertEquals(emptyList<String>(), LongPlayRules.songs(changes, song, first, held))
        assertEquals(
            listOf("Song 1", "Song 2"),
            LongPlayRules.songs(changes, song, first).map {
                it.substringBefore(" played")
            }
        )
        val silence = listOf(Silence(10_000, 13_000))
        assertEquals(
            emptyList<String>(),
            LongPlayRules.silences(silence, listOf(Stop(10_500, 12_600)))
        )
        assertEquals(1, LongPlayRules.silences(silence, listOf(Stop(10_500, 11_500))).size)
        assertEquals(1, LongPlayRules.silences(silence).size)
    }

    @Test fun aSilenceOfOneSecondKeepsTheRuleAndALongerOneBreaksIt() {
        val fine = listOf(Silence(10_000, 11_000), Silence(50_000, 50_100))
        assertEquals(emptyList<String>(), LongPlayRules.silences(fine))
        val long = listOf(Silence(10_000, 11_001), Silence(60_000, 70_000))
        val broken = LongPlayRules.silences(long)
        assertEquals(2, broken.size)
        assertEquals(
            "The sound stopped for 1001 ms, from 10 s after the start of the run, " +
                "and the limit is 1000 ms",
            broken[0]
        )
    }
}
