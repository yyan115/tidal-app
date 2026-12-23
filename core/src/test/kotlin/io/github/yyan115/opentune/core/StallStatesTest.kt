package io.github.yyan115.opentune.core

import java.util.TreeMap
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The states of the answer to an output that stands still, written down. [StallPolicy] has three
 * states: "fresh", where no song got a new output yet, and "once A" and "once B", where that song
 * got one. A row says what the policy answers to a stall of a song, and which state follows.
 */
class StallStatesTest {
    private class Row(val event: String, val from: String, val answer: String, val to: String) {
        override fun toString() = "$from + $event = $answer, $to"
    }

    // A song gets one new output. When that one stops as well, playback stops, and it keeps
    // stopping until the player moves to another song.
    private val table = """
stalled A | fresh | RESTART | once A
stalled B | fresh | RESTART | once B
song changes | fresh | - | fresh
stalled A | once A | GIVE_UP | once A
stalled B | once A | RESTART | once B
song changes | once A | - | fresh
stalled A | once B | RESTART | once A
stalled B | once B | GIVE_UP | once B
song changes | once B | - | fresh
"""

    private val rows = table.trim().lines().map {
        val (event, from, answer, to) = it.split(" | ")
        Row(event, from, answer, to)
    }

    private fun policyIn(state: String) = StallPolicy().also {
        if (state != "fresh") {
            val _ = it.stalled(state.last().toString())
        }
    }

    private fun send(policy: StallPolicy, event: String): String = when (event) {
        "song changes" -> {
            policy.songChanged()
            "-"
        }

        else -> policy.stalled(event.last().toString()).name
    }

    /** The answers to stalls of every song and of two in a row, which tell the states apart. */
    private fun answers(make: () -> StallPolicy) = listOf(
        listOf("A"),
        listOf("B"),
        listOf("A", "A"),
        listOf("B", "B"),
        listOf("A", "B"),
        listOf("B", "A")
    ).map { songs -> make().let { policy -> songs.map { policy.stalled(it) } } }

    @Test fun everyRowHolds() {
        for (row in rows) {
            assertEquals(row.toString(), row.answer, send(policyIn(row.from), row.event))
            assertEquals(
                "State after $row",
                answers { policyIn(row.to) },
                answers { policyIn(row.from).also { val _ = send(it, row.event) } }
            )
        }
    }

    @Test fun everyStateHasOneRowForEveryEvent() {
        for (state in listOf("fresh", "once A", "once B")) {
            assertEquals(
                listOf("song changes", "stalled A", "stalled B"),
                rows.filter { it.from == state }.map { it.event }.sorted()
            )
        }
    }

    @Test fun everyOrderOfStallsAndChangesKeepsTheRules() {
        // A song gets one restart and then a give up, and a change of song starts over.
        val events = listOf("stalled A", "stalled B", "song changes")
        val found = TreeMap<String, List<String>>()
        fun run(order: List<String>) {
            val policy = StallPolicy()
            var restarted: String? = null
            for ((index, event) in order.withIndex()) {
                if (event == "song changes") {
                    policy.songChanged()
                    restarted = null
                    continue
                }
                val song = event.last().toString()
                val answer = policy.stalled(song)
                val expected = if (song == restarted) {
                    StallPolicy.Action.GIVE_UP
                } else {
                    StallPolicy.Action.RESTART
                }
                if (answer != expected) {
                    found.putIfAbsent("Answer", order.take(index + 1) + "-> $answer, not $expected")
                }
                if (answer == StallPolicy.Action.RESTART) restarted = song
            }
        }
        fun walk(order: List<String>) {
            run(order)
            if (order.size < POLICY_LENGTH) events.forEach { walk(order + it) }
        }
        walk(emptyList())
        assertTrue(found.toString(), found.isEmpty())
    }

    /**
     * The detector says that the output stands still when the player plays and its position stays
     * for the limit. A step of a second or more, forward or back, is progress, a position that
     * wanders by less is not, and a player that does not play restarts the wait.
     */
    private class Oracle {
        var now = 0L
        var counted: Long? = null
        var progressAt = 0L

        fun moved(position: Long) {
            val last = counted
            if (last == null || abs(position - last) >= STEP_US) {
                counted = position
                progressAt = now
            }
        }

        fun paused() {
            progressAt = now
        }

        fun reset() {
            counted = null
            progressAt = now
        }

        fun stalled() = now - progressAt >= LIMIT_MS
    }

    @Test fun everyOrderOfPositionsAndTimeKeepsTheRules() {
        val events = listOf("forward", "wander", "wait 1 s", "wait 6 s", "pause", "reset")
        val found = TreeMap<String, List<String>>()
        fun run(order: List<String>) {
            val detector = StallDetector(LIMIT_MS, STEP_US)
            val oracle = Oracle()
            var position = 0L
            for ((index, event) in order.withIndex()) {
                when (event) {
                    "forward" -> {
                        position += 2 * STEP_US
                        detector.moved(position, oracle.now)
                        oracle.moved(position)
                    }

                    "wander" -> {
                        detector.moved(position + STEP_US / 3, oracle.now)
                        oracle.moved(position + STEP_US / 3)
                    }

                    "wait 1 s" -> oracle.now += 1_000

                    "wait 6 s" -> oracle.now += 6_000

                    "pause" -> {
                        if (detector.stalled(false, oracle.now)) {
                            found.putIfAbsent(
                                "Pause",
                                order.take(index + 1) + "-> stalled while paused"
                            )
                        }
                        oracle.paused()
                    }

                    else -> {
                        detector.reset(oracle.now)
                        oracle.reset()
                    }
                }
                val answer = detector.stalled(true, oracle.now)
                if (event != "pause" && answer != oracle.stalled()) {
                    found.putIfAbsent(
                        "Stall",
                        order.take(index + 1) +
                            "-> $answer at ${oracle.now} ms, expected ${oracle.stalled()}"
                    )
                }
                // Asking again changes nothing.
                if (event != "pause" && detector.stalled(true, oracle.now) != answer) {
                    found.putIfAbsent("Repeat", order.take(index + 1) + "-> the answer changed")
                }
                if (event == "pause") oracle.paused()
            }
        }
        fun walk(order: List<String>) {
            run(order)
            if (order.size < DETECTOR_LENGTH) events.forEach { walk(order + it) }
        }
        walk(emptyList())
        assertTrue(found.toString(), found.isEmpty())
    }

    @Test fun randomRunsKeepTheRules() {
        val found = TreeMap<String, List<String>>()
        for (seed in 0L until RUNS) {
            val random = Random(seed)
            val detector = StallDetector(LIMIT_MS, STEP_US)
            val oracle = Oracle()
            val trace = mutableListOf<String>()
            repeat(DEPTH) {
                when (random.nextInt(4)) {
                    0 -> {
                        val position = random.nextLong(-3 * STEP_US, 3 * STEP_US)
                        trace += "position $position at ${oracle.now}"
                        detector.moved(position, oracle.now)
                        oracle.moved(position)
                    }

                    1 -> {
                        oracle.now += random.nextLong(0, 3_000)
                        trace += "time ${oracle.now}"
                    }

                    2 -> {
                        val _ = detector.stalled(false, oracle.now)
                        oracle.paused()
                        trace += "paused at ${oracle.now}"
                    }

                    else -> {
                        val answer = detector.stalled(true, oracle.now)
                        trace += "stalled? $answer at ${oracle.now}"
                        if (answer !=
                            oracle.stalled()
                        ) {
                            found.putIfAbsent("seed $seed", trace.toList())
                        }
                    }
                }
            }
        }
        assertTrue(found.toString(), found.isEmpty())
    }

    private companion object {
        const val POLICY_LENGTH = 7
        const val DETECTOR_LENGTH = 6
        const val RUNS = 300L
        const val DEPTH = 40
        const val LIMIT_MS = 5_000L
        const val STEP_US = 1_000_000L
    }
}
