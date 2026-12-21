package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * One test for each row of [ConnectionStateTable]: the event leads to the state of the row, with
 * the outcome of the row for a song, and the rules of [ConnectionWorld] hold. For a row that the
 * caller cannot send, the test shows that [ConnectionWorld.sendable] says so.
 */
@UnstableApi
@RunWith(Parameterized::class)
class ConnectionStateRowsTest(private val row: ConnectionStateTable.Row) {
    @Test fun theEventLeadsToTheStateOfTheRow() {
        val world = ConnectionWorld()
        for (step in ConnectionStateTable.reached.getValue(row.from)) {
            assertEquals(world.trace.toString(), emptyList<String>(), world.step(step))
        }
        assertEquals("State before ${row.event.label}", row.from, world.state())
        if (row.forbidden) {
            assertFalse(
                "The caller sends ${row.event.label} in ${row.from}",
                world.sendable(row.event)
            )
            return
        }
        assertEquals(world.trace.toString(), emptyList<String>(), world.step(row.event))
        assertEquals(world.trace.toString(), row.to, world.state())
        assertEquals(world.trace.toString(), row.outcome, world.outcome)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun rows(): List<Array<Any>> = ConnectionStateTable.rows.map { arrayOf<Any>(it) }
    }
}
