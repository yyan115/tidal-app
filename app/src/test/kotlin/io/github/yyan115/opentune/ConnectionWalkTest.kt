package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import java.util.TreeMap
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every order of the events of [ConnectionEvent] up to a length, from the setting off with no
 * device. The caller sends only the events that [ConnectionWorld.sendable] allows. After every
 * event the rules of [ConnectionWorld] hold:
 * - Android holds nothing with the setting off, for a device that is gone, or after a release.
 * - While the setting is on and a USB device plays, a song goes out on a connection that holds
 *   it whole, or no output opens. It never goes through the mixer.
 * - A song of more than 16 bits never opens a connection of 16 bits.
 * - The format that Android holds is the one that opened.
 *
 * CONNECTION_WALK_LENGTH sets the length, and CONNECTION_WALK_RUNS and CONNECTION_WALK_SEED set the
 * random runs of 60 events after it. Two classes share the orders and the random runs, see
 * [SHARES].
 */
@UnstableApi
abstract class ConnectionWalk(val share: Int) {
    private val shortest = TreeMap<String, List<String>>()
    private var orders = 0L

    private fun setting(name: String, default: Long) =
        System.getenv(name)?.toLongOrNull() ?: default

    private fun visit(prefix: List<ConnectionEvent>, left: Int) {
        if (prefix.size == 2) {
            val place = prefix[0].ordinal * ConnectionEvent.entries.size + prefix[1].ordinal
            if (!takesPlace(place, share)) return
        }
        orders++
        val world = ConnectionWorld()
        for (event in prefix) {
            for (fault in world.step(event)) {
                val rule = fault.substringBefore(':')
                if ((shortest[rule]?.size ?: Int.MAX_VALUE) > world.trace.size) {
                    shortest[rule] = world.trace + "-> $fault"
                }
            }
        }
        if (left == 0) return
        for (event in ConnectionEvent.entries) {
            if (world.sendable(event)) visit(prefix + event, left - 1)
        }
    }

    private fun random(seed: Long) {
        val random = Random(seed)
        val world = ConnectionWorld()
        repeat(DEPTH) {
            val event = ConnectionEvent.entries.filter(world::sendable).random(random)
            for (fault in world.step(event)) {
                shortest.putIfAbsent(
                    "seed $seed: ${fault.substringBefore(':')}",
                    world.trace + "-> $fault"
                )
            }
        }
    }

    @Test fun everyOrderOfEventsKeepsTheRules() {
        val length = setting("CONNECTION_WALK_LENGTH", LENGTH).toInt()
        visit(emptyList(), length)
        val seed = setting("CONNECTION_WALK_SEED", 0)
        (seed until seed + setting("CONNECTION_WALK_RUNS", RUNS)).ofShare(share).forEach(::random)
        println("Connection walk: $orders orders up to length $length")
        assertTrue(
            shortest.entries.joinToString("\n") { (rule, trace) ->
                "$rule: $trace"
            },
            shortest.isEmpty()
        )
    }

    private companion object {
        const val LENGTH = 6L
        const val RUNS = 500L
        const val DEPTH = 60
    }
}

/** The first share of the orders. */
@UnstableApi
class ConnectionWalkTest : ConnectionWalk(0) {
    @Test fun theWalkReachesEverySongOutcome() {
        // The rules mean something only when songs end in every way: on a connection of each depth,
        // through the mixer, and stopped for each reason.
        val outcomes = mutableSetOf<String>()
        fun walk(prefix: List<ConnectionEvent>, left: Int) {
            val world = ConnectionWorld()
            prefix.forEach { val _ = world.step(it) }
            outcomes += world.outcome
            if (left > 0) {
                for (event in ConnectionEvent.entries.filter(world::sendable)) {
                    walk(
                        prefix + event,
                        left - 1
                    )
                }
            }
        }
        walk(emptyList(), 4)
        assertEquals(
            setOf("-", "mixer", "bp16", "bp24", "stop:unavailable", "stop:refused", "stop:open"),
            outcomes
        )
    }
}

/** The second share of the orders. */
@UnstableApi
class ConnectionWalkSecondTest : ConnectionWalk(1)
