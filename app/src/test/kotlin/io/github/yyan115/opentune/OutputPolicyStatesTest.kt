package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.OutputPolicyState
import java.util.TreeMap
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The states of the mark that a phone gets when it fails the check of the 24-bit output, written
 * down. A state is whether the phone is marked and what the store holds: "free" is not marked with
 * nothing stored, "old" is not marked with a result of another build stored, "saved" is not marked
 * with a result of this build stored that was not read yet, "marked" is marked, with the result
 * stored, and "for now" is marked for as long as the app runs, with nothing stored. A row says
 * which state an event leads to and how often the app was told of a new mark.
 */
class OutputPolicyStatesTest {
    private class Memory(var value: String? = null) : OutputPolicyState.Store {
        override fun read() = value
        override fun write(value: String?) {
            this.value = value
        }
    }

    private class Row(val event: String, val from: String, val to: String, val heard: Int) {
        override fun toString() = "$from + $event = $to, heard $heard"
    }

    // A restart reads the store. A result of another build is forgotten, and one of this build
    // marks the phone again without a call to the listener, because the player starts with it. A
    // mark that is set while the phone is marked changes nothing.
    private val table = """
block | free | marked | 1
block | old | marked | 1
block | saved | marked | 1
block | marked | marked | 0
block | for now | for now | 0
for now | free | for now | 0
for now | old | for now | 0
for now | saved | marked | 0
for now | marked | marked | 0
for now | for now | for now | 0
restore | free | free | 0
restore | old | free | 0
restore | saved | marked | 0
restore | marked | marked | 0
restore | for now | for now | 0
clear | free | free | 0
clear | old | free | 0
clear | saved | free | 0
clear | marked | free | 0
clear | for now | free | 0
"""

    private val rows = table.trim().lines().map {
        val (event, from, to, heard) = it.split(" | ")
        Row(event, from, to, heard.toInt())
    }

    private fun prepare(state: String, memory: Memory, policy: OutputPolicyState) {
        when (state) {
            "old" -> memory.value = "build-0|size"

            "saved" -> memory.value = "build-1|size"

            "marked" -> {
                policy.block("size")
            }

            "for now" -> {
                policy.blockForThisRun("size")
            }
        }
    }

    private fun stateOf(policy: OutputPolicyState, memory: Memory): String {
        val stored = memory.value?.startsWith("build-1|") == true
        return when {
            !policy.floatAllowed -> if (stored) "marked" else "for now"
            memory.value == null -> "free"
            stored -> "saved"
            else -> "old"
        }
    }

    @Test fun everyRowHolds() {
        for (row in rows) {
            val memory = Memory()
            val policy = OutputPolicyState(memory, "build-1")
            prepare(row.from, memory, policy)
            var heard = 0
            policy.onBlocked = { heard++ }
            assertEquals("state before $row", row.from, stateOf(policy, memory))
            when (row.event) {
                "block" -> policy.block("size")
                "for now" -> policy.blockForThisRun("size")
                "restore" -> policy.restore()
                else -> policy.clear()
            }
            assertEquals(row.toString(), row.to, stateOf(policy, memory))
            assertEquals(row.toString(), row.heard, heard)
            // A mark that is kept names this build and the reason of the mark.
            if (row.to == "marked") {
                assertEquals(row.toString(), "build-1|size", memory.value)
            }
        }
    }

    @Test fun everyStateHasOneRowForEveryEvent() {
        for (state in listOf("free", "old", "saved", "marked", "for now")) {
            assertEquals(
                listOf("block", "clear", "for now", "restore"),
                rows.filter { it.from == state }.map { it.event }.sorted()
            )
        }
    }

    @Test fun everyOrderOfEventsKeepsTheRules() {
        // Every order of up to six events, with the second mark of another reason.
        val events = listOf(
            "block",
            "block again",
            "for now",
            "restore",
            "restore in another build",
            "clear"
        )
        val found = TreeMap<String, List<String>>()
        fun run(order: List<String>) {
            val memory = Memory()
            val policy = OutputPolicyState(memory, "build-1")
            var marks = 0
            policy.onBlocked = { marks++ }
            var expectedMarks = 0
            for ((index, event) in order.withIndex()) {
                val wasMarked = !policy.floatAllowed
                when (event) {
                    "block" -> policy.block("size")

                    "block again" -> policy.block("size again")

                    "for now" -> policy.blockForThisRun("silent")

                    "restore" -> policy.restore()

                    "restore in another build" -> {
                        OutputPolicyState(memory, "build-2").restore()
                    }

                    else -> policy.clear()
                }
                if (event.startsWith("block") && !wasMarked) expectedMarks++
                val trace = order.take(index + 1)
                val faults = listOfNotNull(
                    "Mark: floatAllowed and the reason disagree".takeIf {
                        policy.floatAllowed != (policy.blockedReason == null)
                    },
                    "Store: the store holds ${memory.value} for ${policy.blockedReason}".takeIf {
                        memory.value != null && memory.value != "build-1|${policy.blockedReason}"
                    },
                    "For now: a mark for now is stored".takeIf { memory.value == "build-1|silent" },
                    "Listener: told $marks times, expected $expectedMarks".takeIf {
                        marks != expectedMarks
                    },
                    "Clear: a cleared phone keeps its mark".takeIf {
                        event == "clear" && (!policy.floatAllowed || memory.value != null)
                    }
                )
                for (fault in faults) {
                    found.putIfAbsent(
                        fault.substringBefore(':'),
                        trace + "-> $fault"
                    )
                }
            }
        }
        fun walk(order: List<String>) {
            run(order)
            if (order.size < LENGTH) events.forEach { walk(order + it) }
        }
        walk(emptyList())
        assertTrue(found.toString(), found.isEmpty())
    }

    private companion object {
        const val LENGTH = 6
    }
}
