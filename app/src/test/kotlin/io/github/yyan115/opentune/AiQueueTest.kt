package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.isAi
import io.github.yyan115.opentune.playback.removeAiItems
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The songs that TIDAL marks as AI-generated leave the queue when the listener switches AI content
 * off. The player gives the whole queue to Android at every change of it.
 */
@UnstableApi
class AiQueueTest : PlayerBase() {
    /** A queue of [count] songs with an id of their own. [ai] says which of them are marked. */
    private fun songs(count: Int, ai: (Int) -> Boolean): List<Track> = List(count) { place ->
        song(place % h.songs.tracks.size).let { it.copy(title = "Place $place", ai = ai(place)) }
    }

    private fun titles() = (0 until h.player.mediaItemCount).map {
        h.player.getMediaItemAt(it).mediaMetadata.title.toString()
    }

    /** The size of the queue after each change of it while [action] runs. */
    private fun sizes(action: () -> Unit): List<Int> {
        val sizes = mutableListOf<Int>()
        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    sizes += timeline.windowCount
                }
            }
        }
        h.player.addListener(listener)
        action()
        h.player.removeListener(listener)
        return sizes
    }

    /** The number of times that the queue changes while [action] runs. */
    private fun changes(action: () -> Unit) = sizes(action).size

    private fun kept(songs: List<Track>) = songs.filterNot(Track::ai).map(Track::title)

    // Fixes: Freeze when AI content is switched off with thousands of songs in the play queue
    @Test fun theSongsLeaveALongQueueInAFewChanges() {
        val songs = songs(3_000) { it % 3 == 0 }
        h.setQueue(songs, 1_500)
        h.settle()
        assertTrue(songs[1_500].ai)
        val sizes = sizes { h.player.removeAiItems() }
        assertEquals(kept(songs), titles())
        assertEquals("The next song plays", 1_000, h.player.currentMediaItemIndex)
        // The songs after the next one leave. Of the songs before the current one all but one
        // leave, then the others of those that stay come back. The songs after the next one follow,
        // and the current song leaves last. So it is however many songs are marked.
        assertEquals(listOf(1_502, 3, 1_002, 2_001, 2_000), sizes)
    }

    // Fixes the kind (generated): Freeze when AI content is switched off with thousands of songs in the play queue
    @Test fun anyQueueLosesItsMarkedSongsInThreeChangesAtMost() {
        for (seed in 1..40) {
            val random = Random(seed)
            val share = random.nextDouble()
            val songs = songs(random.nextInt(1, 200)) { random.nextDouble() < share }
            val start = random.nextInt(songs.size)
            h.setQueue(songs, start)
            val sizes = sizes { h.player.removeAiItems() }
            val case = "Seed $seed, ${songs.size} songs from ${songs[start].title}"
            assertEquals(case, kept(songs), titles())
            // One change for the marked songs after the current one, one for those before it and
            // one for the current song.
            val after = songs.size - songs.drop(start + 1).count(Track::ai)
            val before = after - songs.take(start).count(Track::ai)
            assertEquals(
                case,
                listOfNotNull(
                    after.takeIf { it < songs.size },
                    before.takeIf { it < after },
                    (before - 1).takeIf { songs[start].ai }
                ),
                sizes
            )
            // The song that plays stays, or the next one that is not marked takes its place.
            val plays = songs.drop(start).firstOrNull { !it.ai } ?: continue
            assertEquals(case, plays.title, titles()[h.player.currentMediaItemIndex])
        }
    }

    @Test fun theSongThatPlaysGoesOnWhenItIsNotMarked() {
        val songs = songs(12) { it in setOf(0, 1, 4, 8, 11) }
        h.setQueue(songs, 5, 1_500)
        h.settle()
        val changes = changes { h.player.removeAiItems() }
        assertEquals(kept(songs), titles())
        assertEquals("Place 5", h.player.currentMediaItem?.mediaMetadata?.title.toString())
        assertEquals(1_500L, h.player.currentPosition)
        assertEquals(2, changes)
    }

    @Test fun marksSideBySideAreTakenOutWithoutTouchingTheOthers() {
        val songs = songs(6) { it in 3..4 }
        h.setQueue(songs)
        val before = (0 until 6).map { h.player.currentTimeline.getUidOfPeriod(it) }
        assertEquals(1, changes { h.player.removeAiItems() })
        assertEquals(
            before - before.subList(3, 5).toSet(),
            (0 until 4).map { h.player.currentTimeline.getUidOfPeriod(it) }
        )
    }

    @Test fun aQueueOfMarkedSongsOnlyIsEmptyAfterwards() {
        h.setQueue(songs(5) { true }, 2)
        h.player.removeAiItems()
        assertEquals(0, h.player.mediaItemCount)
        assertEquals(0, changes { h.player.removeAiItems() })
    }

    @Test fun aQueueWithoutAMarkedSongDoesNotChange() {
        h.setQueue(songs(5) { false }, 2)
        assertEquals(0, changes { h.player.removeAiItems() })
        assertEquals(5, titles().size)
    }

    @Test fun aListenerThatTakesSongsOutMeanwhileIsNoFault() {
        h.setQueue(songs(9) { it % 2 == 0 }, 4)
        var cut = false
        h.player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (!cut && timeline.windowCount > 2) {
                    cut = true
                    h.player.removeMediaItems(2, h.player.mediaItemCount)
                }
            }
        })
        h.player.removeAiItems()
        assertTrue(
            "A marked song stayed",
            (0 until h.player.mediaItemCount).none {
                h.player.getMediaItemAt(it).isAi()
            }
        )
    }
}
