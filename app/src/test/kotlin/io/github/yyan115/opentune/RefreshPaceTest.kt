package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.RefreshPace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lists of the library are read again as a whole. However long they are and however often they change, the reading takes a small share of the time. */
class RefreshPaceTest {
    /** Lets [changes] changes come in, one every [everyMs], while a reading takes [readingMs]. The clock is one of the test. Returns the times of the readings and the last state read. */
    private fun follow(changes: Int, everyMs: Long, readingMs: Long): Pair<List<Long>, Int> =
        runBlocking {
            val library = MutableStateFlow(0)
            var clock = 0L
            val readings = mutableListOf<Long>()
            var read = -1

            // Time passes only while the code waits or reads, and the changes that are due by then come in.
            fun pass(ms: Long) {
                clock += ms
                library.value = minOf((clock / everyMs).toInt(), changes)
            }
            val job =
                launch {
                    RefreshPace.follow(library, now = { clock }, wait = {
                        pass(it)
                        yield()
                    }) {
                        readings +=
                            clock
                        val state = library.value
                        pass(readingMs)
                        read = state
                    }
                }
            // While nothing is read and nothing waits, the time passes by itself until the next change.
            while (read < changes) {
                val before = clock
                yield()
                if (clock == before) pass(everyMs)
            }
            job.cancel()
            readings to read
        }

    @Test fun theReadingsOfALongListTakeATenthOfTheTime() {
        for (readingMs in listOf(5L, 50L, 400L)) {
            val (readings, _) = follow(changes = 2_000, everyMs = 250, readingMs = readingMs)
            val share = readings.size * readingMs / (2_000.0 * 250)
            assertTrue("Readings of $readingMs ms took ${share * 100} % of the time", share <= 0.11)
        }
    }

    @Test fun theLastChangeIsAlwaysRead() {
        for (readingMs in listOf(
            1L,
            300L,
            3_000L
        )) {
            assertEquals(40, follow(changes = 40, everyMs = 250, readingMs = readingMs).second)
        }
    }

    @Test fun aChangeNeverWaitsLongerThanFiveSeconds() {
        assertEquals(0, RefreshPace.waitAfter(0))
        assertEquals(450, RefreshPace.waitAfter(50))
        assertEquals(5_000, RefreshPace.waitAfter(60_000))
    }

    @Test fun changesThatKeepComingDoNotHoldTheReadingBack() {
        // A change every 100 ms is faster than the wait that gathers changes, as in a scan of many files.
        val (readings, _) = follow(changes = 600, everyMs = 100, readingMs = 20)
        assertTrue("Only ${readings.size} readings in a minute", readings.size >= 60)
    }
}
