package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadDoubts
import io.github.yyan115.opentune.data.DownloadRun
import io.github.yyan115.opentune.data.DownloadTurn
import io.github.yyan115.opentune.data.DownloadTurns
import io.github.yyan115.opentune.data.NextJob
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A cancel in the moment in which the run sets the song aside. */
class DownloadTurnsTest {
    private val waiting = mutableListOf("1", "2", "3")

    private val turns = DownloadTurns(object : DownloadTurns.Queue {
        override fun next(run: DownloadRun) =
            waiting.firstOrNull { it !in run.doubts.songs }?.let { DownloadTurn(track(it)) {} }

        override fun remove(trackId: String) {
            waiting.remove(trackId)
        }

        override fun removeWaiting() = waiting.clear()
        override fun drop(trackId: String) = Unit
        override fun idle() = Unit
        override fun startJob(next: NextJob): UUID? = null
    })

    private fun track(id: String) = Track(id, "Song $id", "Artist")

    private fun doubt(id: String) =
        DownloadDoubts.Doubt(track(id), IOException("no song"), 0, refused = false, allTries = true)

    @Test fun aCancelBeforeOrAfterTheSongIsSetAsideLeavesNothingOfIt() {
        for (before in listOf(true, false)) {
            waiting.clear()
            waiting += listOf("1", "2", "3")
            val run = DownloadRun(wifiOnly = false)
            assertEquals(true, turns.begin(run))
            assertEquals("1", turns.next(run)?.track?.id)
            if (before) {
                val _ = turns.cancel("1")
                assertNull(turns.setAside { run.doubts.add(doubt("1"), 2, 2) })
            } else {
                val next = turns.setAside { run.doubts.add(doubt("1"), 2, 2) }
                assertEquals(DownloadDoubts.Next.ASK_ANOTHER, next)
                val _ = turns.cancel("1")
            }
            assertEquals("Cancelled first: $before", emptySet<String>(), run.doubts.songs)
            // The listener asks for the song again, and the run comes to it after the others.
            waiting += "1"
            assertEquals("2", turns.next(run)?.track?.id)
            waiting -= listOf("2", "3")
            assertEquals("Cancelled first: $before", "1", turns.next(run)?.track?.id)
            turns.end(run) { false }
        }
    }
}
