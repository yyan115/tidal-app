package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongTriesTest {
    private val place = 60_000L
    private val other = SongTries.OTHER_PLACE_MS

    @Test fun theFirstTryComesAtOnceAndTheLaterOnesWaitLonger() {
        val tries = SongTries()
        val waits = generateSequence { tries.next("song", place) }.toList()
        assertEquals(SongTries.DEFAULT_WAITS, waits)
        assertEquals(0L, waits.first())
        assertEquals(waits.sorted(), waits)
        assertNull("A song that used every try has none left", tries.next("song", place))
    }

    @Test fun aFailureThatGetsFewerTriesEndsEarlier() {
        val tries = SongTries(listOf(0L, 1L, 2L))
        assertNull(tries.next("song", place, most = 0))
        assertEquals(0L, tries.next("song", place, most = 1))
        assertNull(tries.next("song", place, most = 1))
        // Another failure of the same song at the same place goes on where the tries were.
        assertEquals(1L, tries.next("song", place, most = 3))
        assertEquals(2L, tries.next("song", place, most = 3))
        assertNull(tries.next("song", place, most = 3))
    }

    /** What lies between two failures, and whether the second one has every try again. */
    @Test fun everySongAndEveryPlaceHasItsOwnTries() {
        val cases = listOf(
            Triple("the same song at the same place", "song" to place, false),
            Triple("a moment later in the song", "song" to place + other - 1, false),
            Triple("a moment earlier in the song", "song" to place - other + 1, false),
            Triple("after the song played on", "song" to place + other, true),
            Triple("after the listener went back in the song", "song" to place - other, true),
            Triple("another song", "another" to place, true)
        )
        for ((what, second, fresh) in cases) {
            val tries = SongTries(listOf(0L, 1L))
            assertEquals(what, 0L, tries.next("song", place))
            val expected = if (fresh) 0L else 1L
            assertEquals(what, expected, tries.next(second.first, second.second))
        }
    }

    @Test fun aSongThatTheListenerStartsAgainHasEveryTry() {
        val tries = SongTries(listOf(0L))
        assertEquals(0L, tries.next("song", place))
        assertNull(tries.next("song", place))
        tries.reset()
        assertEquals(0L, tries.next("song", place))
    }
}
