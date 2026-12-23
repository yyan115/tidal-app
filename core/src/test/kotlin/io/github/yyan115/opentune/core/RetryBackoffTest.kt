package io.github.yyan115.opentune.core

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryBackoffTest {
    @Test fun eachTryWaitsAtLeastAsLongAsTheOneBeforeAndThenTheTriesEnd() {
        val backoff = RetryBackoff(random = Middle)
        val waits = generateSequence { backoff.next() }.toList()
        assertEquals(RetryBackoff.DEFAULT_WAITS, waits)
        assertEquals(waits.sorted(), waits)
        assertNull("No further try after the last wait", backoff.next())
        assertNull(backoff.next())
    }

    @Test fun aResetStartsAgainWithTheShortestWait() {
        val backoff = RetryBackoff(listOf(2L, 4L, 6L), Middle)
        assertEquals(2L, backoff.next())
        assertEquals(4L, backoff.next())
        backoff.reset()
        assertEquals(2L, backoff.next())
    }

    @Test fun repeatedFailuresDoNotStartTheScheduleAgain() {
        // Each failed try asks for the next wait. Only a reset goes back to the start.
        val backoff = RetryBackoff(listOf(2L, 4L), Middle)
        assertEquals(listOf(2L, 4L, null, null), List(4) { backoff.next() })
    }

    @Test fun aWaitIsBetweenHalfOfItsTimeAndOneAndAHalfTimesOfIt() {
        for (time in RetryBackoff.DEFAULT_WAITS + listOf(0L, 10_000L, 40_000L)) {
            assertEquals("$time", time / 2, RetryBackoff.wait(time, null, Lowest))
            assertEquals("$time", time, RetryBackoff.wait(time, null, Middle))
            assertEquals("$time", time / 2 + time, RetryBackoff.wait(time, null, Highest))
        }
    }

    @Test fun phonesThatFailTogetherComeBackSpreadOverTheWait() {
        // A thousand phones lose the server at the same moment. No tenth of the time in which they
        // come back has more than a fifth of them.
        val random = Random(20_261_223)
        for (time in RetryBackoff.DEFAULT_WAITS) {
            val waits = List(1_000) { RetryBackoff.wait(time, null, random) }
            val tenths = waits.groupingBy { (it - time / 2) * 10 / (time + 1) }.eachCount()
            assertEquals("$time: $tenths", 10, tenths.size)
            assertTrue("$time: $tenths", tenths.values.max() <= 200)
        }
    }

    @Test fun noTryComesBeforeTheWaitThatTheServerNamed() {
        val limit = RetryBackoff.LONGEST_ASKED_MS
        assertEquals("Two minutes", 120_000L, limit)
        val waits = listOf(1L, 7_000L, limit - 1, limit, limit + 1, 3_600_000L, Long.MAX_VALUE)
        for (asked in waits) {
            val followed = minOf(asked, limit)
            for (time in RetryBackoff.DEFAULT_WAITS) {
                val shortest = RetryBackoff.wait(time, asked, Lowest)
                val longest = RetryBackoff.wait(time, asked, Highest)
                assertEquals("$asked, $time", maxOf(followed, time / 2), shortest)
                assertEquals("$asked, $time", maxOf(followed + time / 2, time / 2 + time), longest)
            }
        }
    }

    @Test fun aWaitThatTheServerNamedTakesTheTryThatItBelongsTo() {
        val backoff = RetryBackoff(listOf(2_000L, 4_000L), Lowest)
        assertEquals(60_000L, backoff.next(asked = 60_000L))
        assertEquals("The next failure names no wait", 2_000L, backoff.next())
        assertNull(backoff.next(asked = 60_000L))
    }
}
