package io.github.yyan115.opentune

import org.junit.Assert.assertEquals
import org.junit.Test

/** The table of [PlayerStateTable] has a row for every state and every event. */
class PlayerStateTableTest {
    @Test fun everyStateHasOneRowForEveryEvent() {
        for (state in PlayerStateTable.reached.keys) {
            val own = PlayerStateTable.rows.filter { it.from == state }.map { it.event }
            assertEquals(
                "Rows of $state",
                PlayerEvent.entries.sortedBy { it.ordinal },
                own.sortedBy { it.ordinal }
            )
        }
    }

    @Test fun everyRowLeadsToAStateOfTheTable() {
        val states = PlayerStateTable.reached.keys
        assertEquals(
            emptyList<String>(),
            PlayerStateTable.rows.map {
                it.to
            }.filter { it !in states }
        )
    }

    @Test fun noRowIsLostFromTheTable() {
        // Six states and eleven events.
        assertEquals(6 * 11, PlayerStateTable.rows.size)
    }
}
