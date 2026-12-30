package io.github.yyan115.opentune

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlacesBeforeShuffle
import io.github.yyan115.opentune.playback.isManual
import io.github.yyan115.opentune.playback.unresolvedItem
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The places of the order from before shuffle, which each save writes. The answer of one save is
 * kept for the next, so the queue changes here between the questions, as it does while the songs
 * play.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlacesBeforeShuffleTest {
    private fun item(id: String, manual: Boolean = false) =
        unresolvedItem(Track(id, "Song", "Artist"), manual)

    private fun key(item: MediaItem) = item.mediaId to item.isManual()

    private fun named(places: List<Int>, items: List<MediaItem>) = places.map { key(items[it]) }

    @Test fun eachSongStandsOnceWhereItIsNow() {
        val first = item("a")
        val second = item("b")
        val again = item("a")
        val places = PlacesBeforeShuffle()
        val before = listOf(first, second, again)

        assertEquals(listOf(1, 0, 2), places.of(before, listOf(second, again, first)))
        assertEquals(
            "one of two copies left",
            listOf(1, 0),
            places.of(before, listOf(second, again))
        )
        assertEquals(
            "a copy stands for the song that the player resolved",
            listOf(0, 1),
            places.of(before, listOf(item("a"), item("b")))
        )
        assertEquals(
            "a song added by hand is another one",
            emptyList<Int>(),
            places.of(listOf(item("a", manual = true)), listOf(first))
        )
    }

    @Test fun theAnswerThatIsKeptFollowsTheQueueAndTheOrder() {
        for (seed in 1..SEEDS) {
            val random = Random(seed)
            fun some() = item("song-${random.nextInt(IDS)}", manual = random.nextInt(8) == 0)
            val items = MutableList(random.nextInt(1, SIZE)) { some() }
            var before: List<MediaItem> = items.shuffled(random)
            val kept = PlacesBeforeShuffle()
            repeat(STEPS) { step ->
                when (random.nextInt(8)) {
                    0 -> items.add(random.nextInt(items.size + 1), some())

                    1 -> if (items.isNotEmpty()) items.removeAt(random.nextInt(items.size))

                    2 -> items.shuffle(random)

                    // The player puts another object in the place of a song that it resolved.
                    3 -> if (items.isNotEmpty()) {
                        val at = random.nextInt(items.size)
                        items[at] = items[at].buildUpon().setUri("file:///resolved").build()
                    }

                    4 -> before = items.shuffled(random)

                    5 -> before = emptyList()
                    // Else the same queue is saved once more.
                }
                val queue = items.toList()
                val what = "seed $seed, step $step"
                val places = kept.of(before, queue)
                assertEquals(what, PlacesBeforeShuffle().of(before, queue), places)
                assertEquals(what, specified(before, queue), places)
            }
        }
    }

    /** The n-th copy of a song in the order from before takes the n-th place of that song. */
    private fun specified(before: List<MediaItem>, queue: List<MediaItem>): List<Int> =
        before.indices.mapNotNull { at ->
            val song = key(before[at])
            val copy = before.take(at).count { key(it) == song }
            queue.indices.filter { key(queue[it]) == song }.getOrNull(copy)
        }

    private companion object {
        const val SEEDS = 200
        const val STEPS = 40
        const val SIZE = 14
        const val IDS = 9
    }
}
