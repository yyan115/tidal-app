package io.github.yyan115.opentune

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.playback.changeQueue
import io.github.yyan115.opentune.playback.removeAiItems
import io.github.yyan115.opentune.playback.removeSong
import io.github.yyan115.opentune.playback.removeSongsOfAccount
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val LONG = 10_000

/** How the player is given another queue, or loses every place of one song. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueChangeTest {
    @Test fun everyPlaceOfAFileLeavesTheQueueWithLittleWork() {
        val file = queuedSong(1, local = true)
        val queue = List(LONG) { if (it % 2 == 0) file else queuedSong(it) }
        for (start in listOf(1, 2)) {
            val player = ModelQueuePlayer(queue, start)
            player.removeSong(file.mediaId)
            assertEquals(queue.filter { it !== file }, player.songs)
            player.assertLittleWork("The removal of one file", LONG)
            // The song that was next plays when the file itself played.
            assertEquals(
                queue[if (start == 1) 1 else 3],
                player.songs[player.currentMediaItemIndex]
            )
        }
    }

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

    @Test fun aSongThatLeavesDoesNotStayWhenItEndsBetweenTwoChanges() {
        val file = queuedSong(1, local = true)
        val marked = listOf(queuedSong(1, ai = true), queuedSong(3, ai = true))
        val account = listOf(queuedSong(1), queuedSong(3))
        val stay = listOf(queuedSong(2, local = true), queuedSong(4, local = true))
        // The song that plays leaves, with another one like it further down.
        val cases = listOf<Triple<String, List<MediaItem>, (ModelQueuePlayer) -> Unit>>(
            Triple("A file", listOf(file, file)) { it.removeSong(file.mediaId) },
            Triple("Marked songs", marked) { it.removeAiItems() },
            Triple("Songs of the account", account) { val _ = it.removeSongsOfAccount(emptySet()) }
        )
        for ((what, leaving, remove) in cases) {
            val player = ModelQueuePlayer(listOf(leaving[0], stay[0], leaving[1], stay[1]))
            player.afterChange = {
                player.afterChange = {}
                player.goTo(1)
            }
            remove(player)
            assertEquals(what, stay, player.songs)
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

    @Test fun aFewGroupsOfSongsLeaveALongQueueWhereTheyStand() {
        val file = queuedSong(1, local = true)
        // Each call has its price in a long queue, and the change of the rest of it costs more than
        // four of them. The group with the next song leaves first.
        for (current in listOf(100, 5_000, 9_000)) {
            for (groups in 1..6) {
                val places = List(groups) { current + 1 + 20 * it }
                val twoEach = places + places.map { it + 1 }
                for (leaving in listOf(
                    places,
                    twoEach,
                    places.map { it - 50 },
                    twoEach.map {
                        it -
                            50
                    }
                )) {
                    val songs = List(LONG) {
                        if (it in leaving &&
                            it != current
                        ) {
                            file
                        } else {
                            queuedSong(it)
                        }
                    }
                    val player = ModelQueuePlayer(songs, current)
                    player.removeSong(file.mediaId)
                    val stay = songs.filter { it !== file }
                    val case = "Song $current, $groups groups, ${leaving.size} songs"
                    assertEquals(case, stay, player.songs)
                    player.assertKeepsPlaying(case, songs[current])
                    player.assertLittleWork(case, LONG)
                    if (groups <= 4) assertEquals(case, groups, player.changes.size)
                    if (groups > 4) assertTrue(case, player.changes.size <= 4)
                }
            }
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
