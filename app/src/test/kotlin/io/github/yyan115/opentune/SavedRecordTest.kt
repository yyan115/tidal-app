package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.current
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows find the saved record of their song without going through the songs of the phone. */
class SavedRecordTest {
    private class Counted(private val songs: List<Track>) : AbstractList<Track>() {
        var reads = 0
        override val size get() = songs.size
        override fun get(index: Int) = songs[index].also { reads++ }
    }

    private fun song(id: Int) = Track("$id", "Song $id", "Someone")

    @Test fun theSongsOfThePhoneAreReadOnceWhateverTheRowsAskFor() {
        val phone = Counted((1..SONGS).map { song(it).copy(localUri = "content://songs/$it") })
        var state = AppState(local = phone)
        // A list of which the phone has half, drawn again at each percent of a download.
        val rows = (SONGS - ROWS / 2 until SONGS + ROWS / 2).map(::song)
        for (percent in 1..100) {
            state = state.copy(syncing = percent % 2 == 0)
            val shown = rows.map(state::current)
            assertEquals(ROWS / 2 + 1, shown.count { it.localUri != null })
        }
        assertTrue("The list was read ${phone.reads} times", phone.reads <= SONGS)
    }

    @Test fun aNewListOfThePhoneShows() {
        val before = AppState(local = listOf(song(1)))
        assertEquals(null, before.current(song(2)).localUri)
        val after = before.copy(local = listOf(song(2).copy(localUri = "content://songs/2")))
        assertEquals("content://songs/2", after.current(song(2)).localUri)
        assertEquals(null, before.current(song(2)).localUri)
    }

    private companion object {
        const val SONGS = 10_000
        const val ROWS = 12
    }
}
