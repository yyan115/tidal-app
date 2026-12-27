package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadDoubts
import io.github.yyan115.opentune.data.DownloadDoubts.Next
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

/** How a run of the downloads goes on when one song after another does not arrive. */
class DownloadDoubtsTest {
    private fun doubt(number: Int, refused: Boolean = false, allTries: Boolean = false) =
        DownloadDoubts.Doubt(
            Track("$number", "Song $number", "Artist"),
            IOException("no song"),
            0,
            refused,
            allTries
        )

    private fun DownloadDoubts.next(count: Int, others: Int, refused: Boolean = false): Next =
        (1..count).map { add(doubt(it, refused), others + count - it) }.last()

    @Test fun twoOtherSongsAreAskedBeforeTheQueueStandsStill() {
        assertEquals(Next.ASK_ANOTHER, DownloadDoubts().next(1, others = 9))
        assertEquals(Next.ASK_ANOTHER, DownloadDoubts().next(2, others = 9))
        assertEquals(Next.HOLD, DownloadDoubts().next(3, others = 9))
        assertEquals(Next.HOLD, DownloadDoubts().next(3, others = 0))
    }

    @Test fun aQueueWithoutAnotherSongStandsStillOrFailsWithAClearAnswer() {
        for (count in 1..2) {
            assertEquals("$count", Next.HOLD, DownloadDoubts().next(count, others = 0))
            assertEquals(
                "$count refused",
                Next.ALL_FAILED,
                DownloadDoubts().next(count, others = 0, refused = true)
            )
        }
        assertEquals(
            "Three refusals are about the account",
            Next.HOLD,
            DownloadDoubts().next(3, others = 0, refused = true)
        )
    }

    @Test fun onlyTheSongsThatHadWhatTheyCouldHaveFail() {
        val doubts = DownloadDoubts()
        val _ = doubts.add(doubt(1, allTries = true), others = 9)
        val _ = doubts.add(doubt(2), others = 8)
        assertEquals(setOf("1", "2"), doubts.songs)
        assertEquals("1", doubts.first?.track?.id)
        assertEquals(listOf("1"), doubts.settle().map { it.track.id })
        assertEquals("Nothing is left", emptySet<String>(), doubts.songs)
        // The second song did not arrive while another one did, so it cannot hold the queue.
        assertEquals(Next.ALL_FAILED, doubts.add(doubt(2, allTries = true), others = 0))
    }

    @Test fun aSongThatLeftTheQueueIsLikeEveryOtherOneWhenItComesBack() {
        val doubts = DownloadDoubts()
        for (leave in listOf({ doubts.forget("1") }, { doubts.forgetAll() })) {
            val _ = doubts.add(doubt(1, refused = true), others = 9)
            leave()
            assertEquals("It is asked again", emptySet<String>(), doubts.songs)
            assertEquals("It has not failed", 0, doubts.settle().size)
            // It was passed over, and a song like that cannot hold the queue.
            val _ = doubts.add(doubt(1), others = 9)
            val _ = doubts.settle()
            leave()
            assertEquals(Next.HOLD, doubts.add(doubt(1), others = 0))
            leave()
        }
    }
}
