package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a run of the player reports when an action throws. The harness throws when the player does
 * not settle, and the test tools of Media3 throw an error of the player. Neither knows the run, so
 * [PlayerRun] names it and its actions, as it does for a fault of a rule.
 */
@UnstableApi
class PlayerRunReportTest : PlayerBase() {
    @Test fun anActionThatThrowsNamesTheRunAndItsActions() {
        val run = run("seed 7")
        run.run(
            step("queue of [0]", Effect.MOVES, listOf(song(0).id)) {
                setQueue(listOf(songs.tracks[0]))
            }
        )
        val thrown =
            IllegalStateException("The player did not settle: 2", RuntimeException("no data"))

        val failure = assertThrows(AssertionError::class.java) {
            run.run(step("break") { throw thrown })
        }

        assertSame(thrown, failure.cause)
        val lines = failure.message!!.lines()
        assertEquals("seed 7 after queue of [0] > break", lines[0])
        assertEquals(
            "    the action threw java.lang.IllegalStateException: The player did not settle: 2, " +
                "caused by java.lang.RuntimeException: no data",
            lines[1]
        )
        assertTrue(lines[2], lines[2].startsWith("    float output: "))
        assertTrue(lines[3], lines[3].startsWith("    integer output: "))
    }
}
