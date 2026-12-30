package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.playback.SessionPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Another song chosen while the player stands still after a lost connection. It plays at once, also
 * when every try of the song before is used.
 */
@UnstableApi
class SongChosenAfterAFailureTest : PlayerBase() {
    private val allTries = RetryBackoff.DEFAULT_WAITS.sum() + 5_000

    private fun session() = SessionPlayer(h.player, h.scope, {}, {}, {}, h.recovery::stopped)

    /**
     * Sets a queue of three songs, at the second one, whose server is lost. The others are on the
     * device, so they play.
     */
    private fun loseTheServerOfTheSecondSong() {
        h.onDevice = false
        h.songs.file(song(2).id).writeBytes(ByteArray(4_096) { (it * 31).toByte() })
        h.setQueue(listOf(song(0), song(2), song(4)), index = 1)
        h.player.play()
        repeat(100) {
            h.settle()
            if (h.recoveries.lastOrNull() == "retry in 2 s" && h.waits) return
            h.tick()
        }
        error("No wait for the server: ${h.recoveries}")
    }

    /** What a listener does to hear another song, on the headset, the screen or in a car. */
    private val choices = listOf<Pair<String, () -> Unit>>(
        "next" to { session().seekToNextMediaItem() },
        "previous" to { session().seekToPreviousMediaItem() },
        "a tap on a song of the queue" to { session().seekTo(2, 0) }
    )

    // Fixes: Silence after Next when the connection was lost
    @Test fun nextPlaysTheNextSongAfterEveryTryWasUsed() {
        loseTheServerOfTheSecondSong()
        h.idle(allTries)
        assertEquals("retries used up", h.recoveries.last())
        session().seekToNextMediaItem()
        h.settle()
        assertTrue(h.recoveries.toString(), h.player.isPlaying)
        assertEquals(2, h.player.currentMediaItemIndex)
    }

    // Fixes the kind (table): Silence after Next when the connection was lost
    @Test fun everySongThatTheListenerChoosesPlaysAtOnce() {
        val moments = mapOf("during a wait" to 0L, "after the last try" to allTries)
        for ((moment, passed) in moments) {
            for ((what, choose) in choices) {
                h.kill()
                h.build()
                loseTheServerOfTheSecondSong()
                h.idle(passed)
                choose()
                h.settle()
                assertTrue("$what $moment: ${h.recoveries}", h.player.isPlaying)
            }
        }
    }

    @Test fun aPausedPlayerStaysPausedAtAnotherSong() {
        loseTheServerOfTheSecondSong()
        session().pause()
        session().seekToNextMediaItem()
        h.idle(1_000)
        assertFalse(h.player.playWhenReady)
        assertFalse(h.player.isPlaying)
    }
}
