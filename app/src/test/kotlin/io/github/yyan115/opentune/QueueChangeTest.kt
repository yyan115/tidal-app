package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.playback.changeQueue
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val LONG = 10_000

/** How the player is given another queue. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueChangeTest {
    @Test fun anyChangeLeavesTheQueueThatWasAskedForWithLittleWork() {
        for (seed in 1..400) {
            val random = Random(seed)
            val count = random.nextInt(1, if (seed % 4 == 0) 3_000 else 60)
            val songs = List(count) { queuedSong(it) }
            val current = random.nextInt(songs.size)
            val playing = songs[current]
            val others = songs.filterIndexed { place, _ -> place != current }
            // Songs stay at both ends, move, leave and join.
            val kept = others.filter { random.nextInt(10) > 0 }.toMutableList()
            val from = random.nextInt(kept.size + 1)
            val to = random.nextInt(from, kept.size + 1)
            when (random.nextInt(3)) {
                0 -> kept.subList(from, to).shuffle(random)
                1 -> kept.addAll(from, List(random.nextInt(5)) { queuedSong(songs.size + it) })
            }
            val at = if (random.nextBoolean()) {
                kept.count { it in songs.subList(0, current) }
            } else {
                random.nextInt(kept.size + 1)
            }
            val asked = kept.toMutableList().apply { add(at, playing) }
            val player = ModelQueuePlayer(songs, current)
            player.changeQueue(asked, at)
            val case = "Seed $seed, ${songs.size} songs, song $current to $at of ${asked.size}"
            assertEquals(case, asked, player.songs)
            assertEquals(case, at, player.currentMediaItemIndex)
            player.assertKeepsPlaying(case, playing)
            player.assertLittleWork(case, maxOf(songs.size, asked.size))
            // A call from a listener of the player may change the queue after the current song. The
            // media session then reads the place of it against the queue of every step.
            if (at == current && asked.subList(0, at) == songs.subList(0, current)) {
                assertTrue(case, player.changes.all { current < it.size })
            }
        }
    }

    @Test fun aLongQueueLosesAFewSongsWhereTheyStand() {
        val songs = List(LONG) { queuedSong(it) }
        // Each of the songs that leave moves all songs behind it, which may be a hundred places for
        // each song of the queue.
        for ((leaving, changes) in listOf(12 to 1, 102 to 1, 103 to 2)) {
            val player = ModelQueuePlayer(songs, 100)
            val asked = songs.subList(0, 200) + songs.subList(200 + leaving, LONG)
            player.changeQueue(asked, 100)
            assertEquals(asked, player.songs)
            assertEquals("Changes when $leaving songs leave", changes, player.changes.size)
        }
    }

    @Test fun aNewOrderThatMovesAHundredThousandPlacesAtMostIsOneChange() {
        // A new order of all songs after the first one moves the square of their number of places.
        for ((songsAfter, changes) in listOf(316 to 1, 317 to 2)) {
            val songs = List(songsAfter + 1) { queuedSong(it) }
            val player = ModelQueuePlayer(songs)
            val asked = songs.take(1) + songs.drop(1).reversed()
            player.changeQueue(asked, 0)
            assertEquals(asked, player.songs)
            assertEquals("Changes with $songsAfter songs after it", changes, player.changes.size)
        }
    }
}
