package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.LibraryOrder
import io.github.yyan115.opentune.ui.LibrarySort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryOrderTest {
    private var titlesRead = 0
    private val order = LibraryOrder<Track>(
        title = {
            titlesRead++
            it.title
        },
        artist = { it.artist }
    )

    private val songs = (1..300).map {
        Track("$it", "Song ${it * 7919 % 211}", "Artist ${it % 13}")
    }

    @Test fun aListIsSortedOnceHoweverOftenTheScreenDrawsItAgain() {
        val _ = order.of(songs, LibrarySort.Title)
        val sorted = titlesRead
        assertTrue("The first call sorts the list", sorted > 0)
        // A download that runs draws the screen again at every step of its progress.
        repeat(30) { val _ = order.of(songs, LibrarySort.Title) }
        assertEquals("The later calls sort nothing", sorted, titlesRead)
    }

    @Test fun aChangedListOrAChangedOrderIsSorted() {
        val _ = order.of(songs, LibrarySort.Title)
        val afterFirst = titlesRead
        val _ = order.of(songs.toList(), LibrarySort.Title)
        val afterOtherList = titlesRead
        assertTrue("Another list is sorted", afterOtherList > afterFirst)
        val _ = order.of(songs.toList(), LibrarySort.Artist)
        assertTrue("Another order is sorted", titlesRead > afterOtherList)
    }

    @Test fun theOrdersAreTheOnesOfTheLibrary() {
        val list = listOf(
            Track("1", "banana", "Zed"),
            Track("2", "Apple", "zed"),
            Track("3", "cherry", "Amy")
        )
        assertEquals(list, order.of(list, LibrarySort.Recent))
        assertEquals(listOf("2", "1", "3"), order.of(list, LibrarySort.Title).map { it.id })
        assertEquals(listOf("3", "2", "1"), order.of(list, LibrarySort.Artist).map { it.id })
    }
}
