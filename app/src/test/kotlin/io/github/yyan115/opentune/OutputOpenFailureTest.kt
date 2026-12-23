package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An output that does not open. The player does not expect an error from a configuration that
 * waited, so the error is the one of the call that starts the stream: a failed configuration, a
 * failed initialization at a buffer, a failed write at the end of a stream. The player stops after
 * it, and a reset brings the output back.
 */
@UnstableApi
class OutputOpenFailureTest {
    private class Case(
        val before: List<SinkEvent>,
        val failing: String,
        val event: SinkEvent,
        val error: Class<out Exception>?,
        val state: String,
        val refusing: Boolean = false
    )

    private val configuration = AudioSink.ConfigurationException::class.java
    private val initialization = AudioSink.InitializationException::class.java
    private val write = AudioSink.WriteException::class.java
    private val held16 = listOf(SinkEvent.CFG16, SinkEvent.DATA_FULL, SinkEvent.CFG16)
    private val heldF = listOf(SinkEvent.CFG16, SinkEvent.DATA_FULL, SinkEvent.CFG_FLOAT)
    private val held24 = listOf(SinkEvent.CFG24, SinkEvent.DATA_FULL, SinkEvent.CFG24)
    private val heldReduced = listOf(SinkEvent.CFG24, SinkEvent.DATA_FULL, SinkEvent.REDUCED)

    private val cases = listOf(
        Case(listOf(SinkEvent.CFG16), "integer", SinkEvent.CFG16, configuration, "i.open"),
        Case(listOf(SinkEvent.CFG24), "integer", SinkEvent.CFG16, configuration, "i.open"),
        Case(listOf(SinkEvent.CFG16), "float", SinkEvent.CFG_FLOAT, configuration, "f.c3"),
        Case(listOf(SinkEvent.CFG16), "float", SinkEvent.CFG24, configuration, "f.open"),
        Case(held16, "integer", SinkEvent.DATA, initialization, "i.open"),
        Case(heldF, "float", SinkEvent.DATA, initialization, "f.c3"),
        Case(held24, "float", SinkEvent.DATA, initialization, "f.open"),
        Case(held16, "integer", SinkEvent.END, write, "i.open"),
        Case(heldF, "float", SinkEvent.END, write, "f.c3"),
        Case(held24, "float", SinkEvent.END, write, "f.open"),
        // A song of more than 16 bits that reaches a bit-perfect connection with 16 is turned down.
        // The stream stays where it is, and the player stops.
        Case(listOf(SinkEvent.CFG16), "none", SinkEvent.REDUCED, configuration, "i.v16", true),
        Case(listOf(SinkEvent.CFG24), "none", SinkEvent.REDUCED, configuration, "f.v16", true),
        Case(heldReduced, "none", SinkEvent.DATA, initialization, "f.v16", true),
        Case(heldReduced, "none", SinkEvent.END, write, "f.v16", true),
        Case(heldReduced, "none", SinkEvent.DATA_FULL, null, "f.w16", true)
    )

    private fun fail(world: SinkWorld, output: String, on: Boolean) {
        when (output) {
            "float" -> world.float.failToOpen = on
            "integer" -> world.integer.failToOpen = on
        }
    }

    @Test fun anOutputThatDoesNotOpenEndsTheCallWithTheErrorOfTheCall() {
        for (case in cases) {
            val world = SinkWorld(refuseReduced = case.refusing)
            for (event in case.before) assertEquals(emptyList<String>(), world.step(event))
            fail(world, case.failing, true)
            val faults = world.step(case.event)
            val label = "${case.before.map { it.label }} then ${case.event.label}"
            assertEquals(label, emptyList<String>(), faults)
            assertEquals(label, case.error, world.thrown?.javaClass)
            assertEquals(label, case.state, world.state())
        }
    }

    @Test fun aResetBringsTheOutputBack() {
        for (case in cases) {
            val world = SinkWorld(refuseReduced = case.refusing)
            case.before.forEach { val _ = world.step(it) }
            fail(world, case.failing, true)
            val _ = world.step(case.event)
            fail(world, case.failing, false)
            assertEquals(emptyList<String>(), world.step(SinkEvent.RESET))
            assertEquals(emptyList<String>(), world.step(SinkEvent.CFG16))
            assertEquals(emptyList<String>(), world.step(SinkEvent.DATA))
            assertTrue(world.trace.toString(), world.thrown == null)
            assertEquals(world.trace.toString(), "i.open", world.state())
        }
    }
}
