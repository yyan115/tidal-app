package io.github.yyan115.opentune

import io.github.yyan115.opentune.LongPlayRules.Change
import io.github.yyan115.opentune.LongPlayRules.Limits
import io.github.yyan115.opentune.LongPlayRules.Reading
import io.github.yyan115.opentune.LongPlayRules.Silence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private val limits = Limits(javaKb = 10 * 1024L, nativeKb = 20 * 1024L, totalKb = 40 * 1024L)

    /** [count] readings, one a minute, whose series follow [java], [native] and [total]. */
    private fun run(
        count: Int,
        java: (Int) -> Long = { 50_000 },
        native: (Int) -> Long = { 30_000 },
        total: (Int) -> Long = { 200_000 }
    ) = List(count) { Reading(it * 60_000L, java(it), native(it), total(it)) }

    private fun memory(readings: List<Reading>) = LongPlayRules.memory(readings, limits)

    @Test fun aSteadyRunKeepsTheMemoryRuleAlsoWhenItNoisesAndGrowsInTheWarmup() {
        val java = { minute: Int ->
            50_000 + if (minute < 12) minute * 3_000L else (minute % 3) * 400L
        }
        val steady = run(60, java = java, total = { 200_000 + it % 5 * 800L })
        assertEquals(emptyList<String>(), memory(steady))
    }

    @Test fun aSeriesThatGrowsPastItsLimitBreaksTheRuleAndTheOthersDoNot() {
        val java = memory(run(60, java = { 50_000 + it * 400L }))
        assertEquals(1, java.size)
        assertTrue(java[0], java[0].startsWith("The Java heap after a collection grew by "))
        assertTrue(java[0], java[0].endsWith("and the limit is 10 MB"))
        val native = memory(run(60, native = { 30_000 + it * 800L }))
        assertTrue(native[0], native[0].startsWith("The native heap grew by "))
        val total = memory(run(60, total = { 200_000 + it * 1_600L }))
        assertTrue(total[0], total[0].startsWith("The memory of the process grew by "))
    }

    @Test fun theGrowthIsMeasuredBetweenTheMiddleOfTheFirstAndTheMiddleOfTheLastFiveReadings() {
        // 60 readings, the warm-up is the first 12 minutes, so the steady readings are 12 to 59.
        val atTheLimit = run(60, java = { if (it >= 55) 50_000L + 10 * 1024 else 50_000L })
        assertEquals(emptyList<String>(), memory(atTheLimit))
        assertEquals(1, memory(run(60, java = { if (it >= 55) 60_241L else 50_000L })).size)
        // One reading that jumps or dips does not move the middle of five.
        val spike = run(60, java = { if (it == 59) 500_000L else 50_000L })
        assertEquals(emptyList<String>(), memory(spike))
        assertEquals(emptyList<String>(), memory(run(60, java = { if (it == 12) 1L else 50_000L })))
    }

    @Test fun aRunThatIsTooShortForAVerdictFailsInsteadOfPassing() {
        val short = memory(run(12))
        assertEquals(1, short.size)
        assertTrue(short[0], short[0].startsWith("Only "))
        assertEquals(listOf("No memory reading was taken"), memory(emptyList()))
    }
}
