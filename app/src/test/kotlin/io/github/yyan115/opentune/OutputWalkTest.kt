package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import java.util.TreeMap
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every order of the events of [SinkEvent] up to a length, from the start of an output with no
 * stream. The caller sends only the events that [SinkWorld.sendable] allows in a state. After
 * every event the rules of [SinkWorld] hold:
 * - No output plays while the player is paused.
 * - No output is told to play twice.
 * - At most one output plays, and it is the output of the stream.
 * - A stream of more than 16 bits never reaches the integer output of a phone that is not marked,
 *   and a stream of 16 bits never reaches the float output.
 * - No buffer that was handed over is lost, repeated or sent to the wrong output, also when the
 *   output changes.
 *
 * The environment variable OUTPUT_WALK_LENGTH sets the length, OUTPUT_WALK_RUNS the number of
 * random runs of OUTPUT_WALK_DEPTH events after the walk, and OUTPUT_WALK_SEED the seed of the
 * first of them. A fault is reported once for each rule, with the shortest order that shows it.
 * Two classes share the orders and the random runs, see [SHARES].
 */
@UnstableApi
abstract class OutputWalk(val share: Int) {
    private val shortest = TreeMap<String, List<String>>()
    private var orders = 0L
    private var leaves = 0L

    private fun setting(name: String, default: Long) =
        System.getenv(name)?.toLongOrNull() ?: default

    private fun replay(events: List<SinkEvent>): SinkWorld {
        val world = SinkWorld(retain = true, refuseReduced = true)
        for (event in events) {
            val faults = world.step(event)
            if (faults.isNotEmpty()) {
                for (fault in faults) {
                    val rule = fault.substringBefore(':')
                    val known = shortest[rule]
                    if (known == null || known.size > world.trace.size) {
                        shortest[rule] = world.trace + "-> $fault"
                    }
                }
            }
        }
        return world
    }

    private fun visit(prefix: List<SinkEvent>, left: Int) {
        if (prefix.size == 2) {
            val place = prefix[0].ordinal * SinkEvent.entries.size + prefix[1].ordinal
            if (!takesPlace(place, share)) return
        }
        orders++
        val world = replay(prefix)
        if (left == 0) {
            leaves++
            return
        }
        for (event in SinkEvent.entries) {
            if (world.sendable(event) && world.useful(event)) visit(prefix + event, left - 1)
        }
    }

    private fun random(seed: Long, depth: Int) {
        val random = Random(seed)
        val world = SinkWorld(retain = true, refuseReduced = true)
        repeat(depth) {
            val event = SinkEvent.entries.filter {
                world.sendable(it) && world.useful(it)
            }.random(random)
            val faults = world.step(event)
            for (fault in faults) {
                shortest.putIfAbsent(
                    "seed $seed: ${fault.substringBefore(':')}",
                    world.trace + "-> $fault"
                )
            }
        }
    }

    @Test fun everyOrderOfEventsKeepsTheRules() {
        val length = setting("OUTPUT_WALK_LENGTH", LENGTH).toInt()
        val started = System.nanoTime()
        visit(emptyList(), length)
        val seed = setting("OUTPUT_WALK_SEED", 0)
        val runs = setting("OUTPUT_WALK_RUNS", RUNS)
        val shared = (seed until seed + runs).ofShare(share)
        for (run in shared) random(run, setting("OUTPUT_WALK_DEPTH", DEPTH).toInt())
        println(
            "Output walk: $orders orders up to length $length, $leaves of that length, " +
                "${shared.size} random runs, ${(System.nanoTime() - started) / 1_000_000} ms"
        )
        assertTrue(
            shortest.entries.joinToString("\n") { (rule, trace) -> "$rule: $trace" },
            shortest.isEmpty()
        )
    }

    private companion object {
        const val LENGTH = 6L
        const val RUNS = 2_000L
        const val DEPTH = 60L
    }
}

/** The first share of the orders. */
@UnstableApi
class OutputWalkTest : OutputWalk(0)

/** The second share of the orders. */
@UnstableApi
class OutputWalkSecondTest : OutputWalk(1)
