package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import java.util.TreeMap
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every order of the events of [PlayerEvent] up to a length, with the player of the app, from an
 * empty player: all events but the song that cannot play up to PLAYER_WALK_LENGTH events, and five
 * events up to one event more. PLAYER_WALK_PART, such as 3/10, takes one part of the orders, which
 * the first two events of an order choose, so that several runs share a long walk. After every
 * event the rules of [PlayerRules] hold, among them that no output is told to play twice, that no
 * output gets a buffer before it was configured and that only one output plays. A fault is reported
 * once for each rule, with the shortest order. Two classes share the orders, see [SHARES].
 */
@UnstableApi
abstract class PlayerWalk(val share: Int) : PlayerBase() {
    private val shortest = TreeMap<String, List<String>>()
    private var orders = 0

    private fun replay(order: List<PlayerEvent>): PlayerStateWorld {
        h.kill()
        h.preferences.edit().clear().commit()
        h.build()
        val world = PlayerStateWorld(h, rules)
        for (event in order) world.send(event)
        for (fault in world.faults) {
            val rule = fault.lines()[1].trim().substringBefore(':')
            if ((shortest[rule]?.size ?: Int.MAX_VALUE) > order.size) {
                shortest[rule] = world.trace + "-> " + fault.lines()[1].trim()
            }
        }
        return world
    }

    private val part = (System.getenv("PLAYER_WALK_PART") ?: "1/1").split('/').map(String::toInt)

    /** Runs the orders that begin with [prefix], but those of up to [known] events. */
    private fun visit(
        prefix: List<PlayerEvent>,
        events: List<PlayerEvent>,
        left: Int,
        known: Int = -1
    ) {
        if (prefix.size == 2) {
            val place = prefix[0].ordinal * PlayerEvent.entries.size + prefix[1].ordinal
            if (!takesPlace(place, share, part[0], part[1])) return
        }
        if (prefix.size > known) {
            orders++
            val world = replay(prefix)
            if (left == 0 || world.faults.isNotEmpty()) return
        }
        for (event in events) visit(prefix + event, events, left - 1, known)
    }

    @Test fun everyOrderOfEventsKeepsTheRules() {
        val length = System.getenv("PLAYER_WALK_LENGTH")?.toIntOrNull() ?: LENGTH
        val all = PlayerEvent.entries - PlayerEvent.DAMAGED
        visit(emptyList(), all, length)
        val ofAll = orders
        // The shorter orders of these events are among those of all events.
        visit(emptyList(), CORE, length + 1, known = length)
        println(
            "Player walk: $ofAll orders of ${all.size} events up to length $length, ${orders - ofAll} orders of ${CORE.size} events of length ${length + 1}"
        )
        assertTrue(
            shortest.entries.joinToString("\n") { (rule, trace) ->
                "$rule: $trace"
            },
            shortest.isEmpty()
        )
    }

    private companion object {
        const val LENGTH = 3
        val CORE = listOf(
            PlayerEvent.QUEUE2,
            PlayerEvent.PLAY,
            PlayerEvent.PAUSE,
            PlayerEvent.SEEK,
            PlayerEvent.TO_END
        )
    }
}

/** The first share of the orders. */
@UnstableApi
class PlayerWalkTest : PlayerWalk(0)

/** The second share of the orders. */
@UnstableApi
class PlayerWalkSecondTest : PlayerWalk(1)
