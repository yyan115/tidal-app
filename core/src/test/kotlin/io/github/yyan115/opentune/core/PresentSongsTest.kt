package io.github.yyan115.opentune.core

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PresentSongsTest {
    private val here = List(3) { Track("$it", "Song $it", "Artist") }
    private val gone = Track("local:missing:1", "Gone", "Artist")

    @Test fun aMissingSongGivesItsPlaceToTheNextOne() {
        val list = listOf(here[0], gone, here[1], here[2], gone)
        // The chosen place, and the place among the songs that are there.
        for ((chosen, start) in listOf(0 to 0, 1 to 1, 2 to 1, 3 to 2)) {
            val present = PresentSongs.of(list, chosen)!!
            assertEquals(here, present.songs)
            assertEquals("chosen $chosen", start, present.start)
        }
        assertNull(PresentSongs.of(list, 4))
        assertNull(PresentSongs.of(listOf(gone, gone), 0))
    }

    /** A choice that always falls on the [number]th of the possible ones. */
    private class Choice(private val number: Int) : Random() {
        override fun nextBits(bitCount: Int) = 0
        override fun nextInt(until: Int) = number.also { check(it < until) }
    }

    @Test fun aShuffleStartsAtASongThatHasItsFileWhicheverIsChosen() {
        val list = listOf(gone, here[0], gone, gone, here[1], here[2], gone)
        val starts = here.indices.map { PresentSongs.anyStart(list, Choice(it)) }
        assertEquals(listOf(1, 4, 5), starts)
        assertEquals(0, PresentSongs.anyStart(listOf(gone, gone)))
    }

    @Test fun aShuffleStartsAtASongThatDidNotPlayLatelyWhileThereIsOne() {
        val list = listOf(here[0], gone, here[1], here[2])
        assertEquals(3, PresentSongs.anyStart(list, Choice(0), setOf("0", "1")))
        // When all of them played lately, each song that has its file can start.
        val all = here.map(Track::id).toSet()
        assertEquals(
            listOf(0, 2, 3),
            here.indices.map {
                PresentSongs.anyStart(list, Choice(it), all)
            }
        )
    }

    @Test fun aListWithAllItsFilesStaysAsItIs() {
        val present = PresentSongs.of(here, 2)!!
        assertEquals(here to 2, present.songs to present.start)
    }
}
