package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The saved queue that a kill cut while it was written. The text of the queue cut at any length
 * gives the whole queue or no queue, and never a queue of fewer songs, so that a queue does not
 * lose its place.
 */
class SavedQueueKillTest {
    private val tracks = (1..4).map { Track("20$it", "Song $it", "Artist", "Album", addedAt = 1L) }
    private val queue = QueueSnapshot(
        tracks.map(JsonCodec::storeTrack),
        listOf(false, true, false, false),
        2,
        90_000,
        shuffle = true,
        repeat = 1
    )

    private fun saved(text: String, marks: String = queue.manualMarks()) = SavedQueue.read(
        mapOf(
            "queue" to text,
            "manual" to marks,
            "index" to queue.index,
            "position" to queue.positionMs,
            "shuffle" to queue.shuffle,
            "repeat" to queue.repeat
        )
    ) { runCatching { JsonCodec.decodeTracks(it) }.getOrNull() }

    @Test fun aQueueThatIsWholeComesBackWithItsPlaceAndItsModes() {
        val back = saved(queue.tracksJson())!!
        assertEquals(tracks, back.tracks)
        assertEquals(queue.manual, back.manual)
        assertEquals(2, back.index)
        assertEquals(90_000L, back.positionMs)
        assertTrue(back.shuffle)
        assertEquals(1, back.repeat)
    }

    @Test fun aQueueCutAtAnyLengthComesBackWholeOrNotAtAll() {
        val whole = queue.tracksJson()
        for (length in 0 until whole.length) {
            val back = saved(whole.take(length))
            assertTrue("cut after $length of ${whole.length} signs", back == null)
        }
        assertNotNull(saved(whole))
    }

    @Test fun marksCutAtAnyLengthKeepTheQueueAndMarkNoSongThatWasNotMarked() {
        val marks = "1,3"
        for (length in 0..marks.length) {
            val back = saved(queue.tracksJson(), marks.take(length))!!
            assertEquals(tracks, back.tracks)
            assertTrue(back.manual.indices.all { !back.manual[it] || it in setOf(1, 3) })
        }
    }
}
