package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * One test for each row of [OutputStateTable], with the player paused and with the player
 * playing: the event leads to the state of the row, and the rules of [SinkWorld] hold. For a row
 * that the caller cannot send, the test shows that [SinkWorld.sendable] says so.
 */
@UnstableApi
@RunWith(Parameterized::class)
class OutputStateRowsTest(private val row: OutputStateTable.Row, private val playing: Boolean) {
    @Test fun theEventLeadsToTheStateOfTheRow() {
        val world = SinkWorld()
        val steps = OutputStateTable.reached.getValue(row.from) +
            if (playing) listOf(SinkEvent.PLAY) else emptyList()
        for (step in steps) {
            assertEquals(
                world.trace.toString(),
                emptyList<String>(),
                world.step(step)
            )
        }
        assertEquals("State before ${row.event.label}", row.from, world.state())
        if (row.forbidden || (playing && row.event == SinkEvent.PLAY)) {
            assertFalse(
                "The caller sends ${row.event.label} in ${row.from}",
                world.sendable(row.event)
            )
            return
        }
        val faults = world.step(row.event)
        assertEquals(world.trace.toString(), emptyList<String>(), faults)
        assertEquals(world.trace.toString(), row.to, world.state())
        assertEquals(
            "Output told to play after ${row.event.label}",
            row.event == SinkEvent.PLAY ||
                (playing && row.event != SinkEvent.RESET && row.event != SinkEvent.PAUSE),
            world.told
        )
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}, playing={1}")
        fun rows(): List<Array<Any>> = OutputStateTable.rows.flatMap { row ->
            listOf(arrayOf<Any>(row, false), arrayOf<Any>(row, true))
        }
    }
}
