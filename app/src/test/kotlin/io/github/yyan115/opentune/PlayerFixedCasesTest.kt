package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player of the app plays in cases that the listener meets every day. Every action is followed
 * by the rules of [PlayerRules], and the cases check what the action must do on top of them.
 */
@UnstableApi
class PlayerFixedCasesTest : PlayerBase() {
    /** A queue of the songs [numbers], ready and paused at its start. */
    private fun queueOf(vararg numbers: Int) = step(
        "queue of ${numbers.toList()}",
        Effect.MOVES,
        numbers.map { song(it).id }
    ) { setQueue(numbers.map { songs.tracks[it] }) }

    @Test fun aQueuePlaysToTheEnd() {
        val run = run("play to the end")
        run.run(queueOf(0, 1))
        run.run(play())
        run.run(step("play to the end") { idle(10_000) })
        run.assertNoFaults()
        val last = run.last!!
        assertEquals(Player.STATE_ENDED, last.state)
        assertEquals(1, last.index)
        // Every sample of both songs reached the output of its depth, and none the other one.
        assertEquals(BYTES_16, h.integer.takenBytes)
        assertEquals(BYTES_24, h.float.takenBytes)
    }

    @Test fun pausingStopsTheSoundAndResumingContinuesFromTheSamePlace() {
        val run = run("pause and resume")
        run.run(queueOf(0))
        run.run(play())
        run.run(playFor(1_500))
        run.run(pause())
        val paused = run.last!!
        assertTrue(paused.positionMs >= 1_500)
        run.run(step("wait") { idle(30_000) })
        run.assertNoFaults()
        assertEquals(paused.positionMs, run.last!!.positionMs)
        assertEquals(paused.integerBytes, run.last!!.integerBytes)
        run.run(play())
        run.run(playFor(500))
        run.assertNoFaults()
        assertTrue(run.last!!.positionMs >= paused.positionMs + 500)
        assertTrue(run.last!!.integerBytes > paused.integerBytes)
    }

    @Test fun aSeekMovesThePositionWhetherPausedOrPlaying() {
        val run = run("seek")
        run.run(queueOf(0))
        run.run(seek(2_500))
        assertEquals(2_500L, run.last!!.positionMs)
        run.run(play())
        run.run(playFor(300))
        run.run(seek(100))
        run.assertNoFaults()
        assertTrue(run.last!!.positionMs in 100L..400L)
        run.run(seek(3_900))
        run.run(playFor(1_000))
        run.assertNoFaults()
    }

    @Test fun skipsGoForwardAndBackThroughTheQueue() {
        val run = run("skips")
        run.run(queueOf(0, 1, 2))
        run.run(play())
        run.run(next())
        assertEquals(1, run.last!!.index)
        run.run(playFor(1_000))
        // Within the first seconds a skip back goes to the song before. Later it starts the song
        // again.
        run.run(previous())
        assertEquals(0, run.last!!.index)
        run.run(next())
        run.run(next())
        assertEquals(2, run.last!!.index)
        // The last song has no next one.
        run.run(next())
        assertEquals(2, run.last!!.index)
        run.run(playFor(4_000))
        run.run(previous())
        assertEquals(2, run.last!!.index)
        assertTrue(run.last!!.positionMs < 1_000)
        run.assertNoFaults()
    }

    @Test fun repeatOneAndRepeatAllLoopAndShuffleKeepsTheSongs() {
        val run = run("repeat and shuffle")
        run.run(queueOf(0, 1, 2, 3, 4, 5))
        run.run(repeat(Player.REPEAT_MODE_ONE))
        run.run(play())
        run.run(playFor(6_000))
        assertEquals(0, run.last!!.index)
        run.run(repeat(Player.REPEAT_MODE_ALL))
        run.run(next())
        run.run(shuffle(true))
        val shuffled = run.last!!
        assertEquals(1, shuffled.index)
        assertEquals(listOf("song-0", "song-1"), shuffled.queue.take(2))
        assertEquals(listOf(0, 1, 2, 3, 4, 5).map { song(it).id }, shuffled.queue.sorted())
        run.run(playFor(9_000))
        run.run(shuffle(false))
        assertEquals(listOf(0, 1, 2, 3, 4, 5).map { song(it).id }, run.last!!.queue)
        // The saved order is the order that plays, and shuffle comes back as it was.
        run.run(shuffle(true))
        run.run(
            step("build again", Effect.REBUILD, ids()) {
                stop()
                val _ = restore()
            }
        )
        run.run(step("check") {})
        assertTrue(run.last!!.shuffle)
        run.assertNoFaults()
    }

    /**
     * The next song is the same one again, and it takes the place that the song before it had, so
     * only the entry of the queue tells the two apart.
     */
    @Test fun aSongThatIsInTheQueueTwiceEndsWhileShuffleTurnsOff() {
        val run = run("the same song twice")
        run.run(queueOf(0, 0, 1))
        run.run(shuffle(true))
        val other = ids().indexOf("song-1")
        run.run(
            step("move song 1 to the start", Effect.MOVES, listOf("song-1", "song-0", "song-0")) {
                player.moveMediaItem(other, 0)
            }
        )
        run.run(play())
        run.run(seek(4_458))
        val before = run.last!!
        run.run(shuffle(false))
        val after = run.last!!
        assertEquals(listOf("song-0", "song-0", "song-1"), after.queue)
        assertEquals(listOf(1, "song-0"), listOf(before.index, before.mediaId))
        assertEquals(listOf(1, "song-0"), listOf(after.index, after.mediaId))
        assertTrue("${before.positionMs}", after.positionMs < before.positionMs)
        run.assertNoFaults()
    }

    @Test fun theQueueChangesWhilePlaying() {
        val run = run("queue changes")
        run.run(queueOf(0, 1, 2))
        run.run(play())
        run.run(playFor(500))
        run.run(addNext(3))
        assertEquals(listOf("song-0", "song-3", "song-1", "song-2"), run.last!!.queue)
        assertEquals(listOf(false, true, false, false), run.last!!.manual)
        run.run(
            step(
                "add song 4 last",
                Effect.NONE,
                listOf("song-0", "song-3", "song-4", "song-1", "song-2")
            ) { add(song(4), playNext = false) }
        )
        assertEquals(listOf(false, true, true, false, false), run.last!!.manual)
        run.run(
            step("remove song 1", Effect.MOVES, listOf("song-0", "song-3", "song-4", "song-2")) {
                player.removeMediaItem(3)
            }
        )
        // Removing the song that plays goes on with the next one.
        run.run(
            step("remove the song that plays", Effect.MOVES, listOf("song-3", "song-4", "song-2")) {
                player.removeMediaItem(0)
            }
        )
        assertEquals("song-3", run.last!!.mediaId)
        run.run(playFor(500))
        run.run(
            step("move the last song up", Effect.MOVES, listOf("song-3", "song-2", "song-4")) {
                player.moveMediaItem(2, 1)
            }
        )
        run.run(
            step("new queue", Effect.MOVES, listOf("song-5", "song-1")) {
                setQueue(listOf(songs.tracks[5], songs.tracks[1]))
            }
        )
        assertEquals("song-5", run.last!!.mediaId)
        run.run(playFor(500))
        run.assertNoFaults()
    }

    @Test fun aChangeBetween16BitAnd24BitSongsNeverSoundsWhilePaused() {
        val run = run("depth changes")
        run.run(queueOf(0, 1, 2, 3))
        run.run(play())
        run.run(playFor(500))
        assertTrue(run.last!!.integerTold)
        run.run(next())
        run.run(playFor(500))
        assertTrue(run.last!!.floatTold)
        assertFalse(run.last!!.integerTold)
        // The song of 16 bits that follows comes after a pause, when the output of the song before
        // it was told to play last.
        run.run(pause())
        run.run(next())
        assertFalse(run.last!!.integerTold)
        assertFalse(run.last!!.floatTold)
        run.run(step("wait") { idle(5_000) })
        run.run(play())
        run.run(playFor(500))
        assertTrue(run.last!!.integerTold)
        assertFalse(run.last!!.floatTold)
        run.run(pause())
        run.run(next())
        run.run(next())
        run.assertNoFaults()
    }

    @Test fun thePlayerIsBuiltAgainFromTheSavedQueue() {
        val run = run("stop and build again")
        run.run(queueOf(0, 1, 2, 3))
        run.run(repeat(Player.REPEAT_MODE_ALL))
        run.run(play())
        run.run(next())
        run.run(addNext(5))
        run.run(playFor(1_200))
        run.run(pause())
        val before = run.last!!
        run.run(
            step("stop and build again", Effect.REBUILD, before.queue) {
                stop()
                val _ = restore()
            }
        )
        run.run(step("wait") { idle(1_000) })
        run.assertNoFaults()
        val after = run.last!!
        assertEquals(before.queue, after.queue)
        assertEquals(before.manual, after.manual)
        assertEquals(before.index, after.index)
        assertEquals(before.positionMs, after.positionMs)
        assertEquals(Player.REPEAT_MODE_ALL, after.repeat)
        assertFalse(after.playWhenReady)
        // A player that died in the middle of a song starts from the last save.
        run.run(play())
        run.run(playFor(700))
        run.run(
            step("kill and build again", Effect.REBUILD, before.queue) {
                kill()
                val _ = restore()
            }
        )
        run.run(step("wait") { idle(1_000) })
        run.assertNoFaults()
        assertEquals(before.queue, run.last!!.queue)
    }

    private companion object {
        /** The data of a song of 4 s, with 2 channels at 8 kHz. */
        const val BYTES_16 = 4 * 8_000 * 2 * 2L
        const val BYTES_24 = 4 * 8_000 * 2 * 3L
    }
}
