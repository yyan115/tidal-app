package io.github.yyan115.opentune.core

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The song that the listener tapped plays, whatever the list around it holds. */
class ChosenSongTest {
    private fun song(id: Int) = Track("$id", "Song $id", "Artist", addedAt = id.toLong())

    /** Copies of one song that differ, as the app gets them. */
    private val copies = listOf<(Track) -> Track>(
        { it },
        { it.copy(addedAt = it.addedAt + 1) },
        { it.copy(localUri = "file:///song.flac", quality = "FLAC") },
        { it.copy(title = "Another title", album = "Another album") }
    )

    @Test fun theChosenSongPlaysAndEverySongOfTheListIsThereOnce() {
        val random = Random(20_261_226)
        repeat(2_000) { round ->
            val list = (0 until random.nextInt(12)).shuffled(random).map(::song)
            val chosen = copies.random(random)(song(random.nextInt(12)))
            val (queue, start) = list.startingAt(chosen)
            assertEquals("Round $round: the song that starts", chosen.id, queue[start].id)
            val ids = list.map(Track::id)
            assertEquals(
                "Round $round: the songs of the queue",
                if (chosen.id in ids) ids else listOf(chosen.id) + ids,
                queue.map(Track::id)
            )
        }
    }

    @Test fun aListThatHoldsTheSongIsTheQueueItself() {
        val list = List(10_000, ::song)
        val (queue, start) = list.startingAt(song(9_999).copy(addedAt = 0))
        assertSame("A long list is not copied", list, queue)
        assertEquals(9_999, start)
    }
}
