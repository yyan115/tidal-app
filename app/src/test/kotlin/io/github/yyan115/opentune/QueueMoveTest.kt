package io.github.yyan115.opentune

import io.github.yyan115.opentune.ui.queueMove
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** A song that is dragged in the queue goes where it is dropped, whatever changed meanwhile. */
class QueueMoveTest {
    private fun <T> List<T>.moved(from: Int, to: Int) =
        toMutableList().also { it.add(to, it.removeAt(from)) }

    // Fixes: Wrong song moved in the queue when a car or watch changed it during a drag
    @Test fun theHeldSongIsMovedAfterTheSongAboveItIsGone() {
        val queue = listOf("a", "b", "c", "d", "e")
        val rows = queue.mapIndexed { place, id -> place.toLong() to id }
        // "b" is dragged below "d", and "a" leaves the queue meanwhile.
        val shown = rows.moved(1, 3)
        val now = queue - "a"
        val move = checkNotNull(queueMove(shown, held = 1, now))
        assertEquals(listOf("c", "d", "b", "e"), now.moved(move.first, move.second))
    }

    // Fixes the kind (generated): Wrong song moved in the queue when a car or watch changed it during a drag
    @Test fun theHeldSongStandsBehindTheNearestSongAboveItThatIsStillThere() {
        repeat(5_000) { run ->
            val random = Random(run)
            val queue = List(random.nextInt(1, 12)) { "song ${random.nextInt(20)}" }.distinct()
            val rows = queue.mapIndexed { place, id -> place.toLong() to id }
            val held = random.nextInt(queue.size)
            val dropped = random.nextInt(queue.size)
            val shown = rows.moved(held, dropped)
            val others = (queue - queue[held]).filter { random.nextInt(4) > 0 }
            val added = List(random.nextInt(3)) { "new $it" }
            val now = (others + queue[held] + added).shuffled(random)
            val move = queueMove(shown, held.toLong(), now)
            val after = move?.let { now.moved(it.first, it.second) } ?: now
            val above = shown.take(dropped).map { it.second }.lastOrNull { it in now }
            val expected = if (above == null) 0 else after.indexOf(above) + 1
            assertEquals("run $run: $queue, $shown, $now", expected, after.indexOf(queue[held]))
        }
    }

    @Test fun aSongThatIsTwiceInTheQueueIsMovedAsTheOneThatWasHeld() {
        val rows = listOf(0L to "a", 1L to "b", 2L to "a", 3L to "c")
        // The second "a" is dragged to the end.
        val move = queueMove(rows.moved(2, 3), held = 2, listOf("a", "b", "a", "c"))
        assertEquals(2 to 3, move)
        assertEquals(null, queueMove(rows, held = 2, listOf("a", "b")))
    }
}
