package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tables of [OutputStateTable] have a row for every state and every event. */
@UnstableApi
class OutputStateTableTest {
    private val rows = OutputStateTable.rows
    private val marked = rows.map { it.from }.filter { it.endsWith("!") }.toSet()
    private val states = rows.map { it.from }.toSet() - marked
    private val absent = emptySet<Pair<String, SinkEvent>>()
    private val events = SinkEvent.entries.filter { it.tabled } - SinkEvent.BLOCK - SinkEvent.DRAIN

    @Test fun everyStateHasOneRowForEveryEvent() {
        for (state in states) {
            val own = rows.filter { it.from == state }.map { it.event }
            assertEquals(
                "Rows of $state",
                events.filter { (state to it) !in absent }.sortedBy { it.ordinal },
                own.sortedBy { it.ordinal }
            )
        }
    }

    @Test fun everyRowLeadsToAStateOfTheTables() {
        for (row in rows.filterNot { it.forbidden }) {
            assertTrue("${row.to} is not a state of the tables", row.to in states + marked)
        }
    }

    @Test fun everyStateHasAWayToReachIt() {
        for (state in states + marked) {
            assertTrue("No way to reach $state", state in OutputStateTable.reached)
        }
    }

    @Test fun noRowIsLostFromTheTables() {
        // Ten states of a stream and twelve of waiting with thirteen events each, and the rows of
        // the marked phone.
        assertEquals(130 + 156 + 13, rows.size)
    }
}
