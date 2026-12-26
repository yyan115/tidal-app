package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** How [PlayerHarness] waits for the player, with songs that arrive when the test says so. */
@UnstableApi
class PlayerHarnessTest : PlayerBase() {
    @Test fun aLoadThatAChangeOfTheRepeatModeEndsDoesNotStopTheRun() {
        h.loads.held = true
        h.setQueue(listOf(song(0), song(1)))
        h.loadNext()
        // The player gets ready with the first song while the second one is on its way.
        var passes = 0
        while (h.player.playbackState != Player.STATE_READY && passes++ < 100) h.tick(10)
        assertEquals(Player.STATE_READY, h.player.playbackState)
        assertEquals("Songs on their way", 1, h.loads.waiting)

        h.player.repeatMode = Player.REPEAT_MODE_ONE
        h.tick(0)
        assertTrue("The player says that it loads the song it dropped", h.player.isLoading)
        h.loadRest()
        h.settle()

        assertEquals(Player.STATE_READY, h.player.playbackState)
        assertFalse(h.player.isLoading)
    }

    @Test fun aSongThatNeverArrivesEndsTheRun() {
        h.loads.held = true
        h.setQueue(listOf(song(0)))
        val failure = assertThrows(IllegalStateException::class.java) { h.settle() }
        assertEquals(
            "The player did not settle in 2000 ms of its clock: state 2, loading true",
            failure.message
        )
    }
}
