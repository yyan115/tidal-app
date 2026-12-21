package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test

/** The table of [ConnectionStateTable] has a row for every state and every event. */
@UnstableApi
class ConnectionStateTableTest {
    @Test fun everyStateHasOneRowForEveryEvent() {
        for (state in ConnectionStateTable.reached.keys) {
            val own = ConnectionStateTable.rows.filter { it.from == state }.map { it.event }
            assertEquals(
                "Rows of $state",
                ConnectionEvent.entries.sortedBy { it.ordinal },
                own.sortedBy { it.ordinal }
            )
        }
    }

    @Test fun noRowIsLostFromTheTable() {
        // Six states and thirteen events.
        assertEquals(6 * 13, ConnectionStateTable.rows.size)
    }
}
