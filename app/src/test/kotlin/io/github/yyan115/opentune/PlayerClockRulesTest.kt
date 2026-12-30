package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A rule for the tests that run a player on the build machine, see [PlayerClock]. */
class PlayerClockRulesTest {
    private val tests = File("src/test/kotlin/io/github/yyan115/opentune").walkTopDown()
        .filter { it.extension == "kt" && it.name != "PlayerClockRulesTest.kt" }.toList()

    /**
     * A clock that moves by itself, or a wait for something that the thread of the player changes.
     * The player goes on beside the test after both of them, for as long as the machine lets it.
     */
    private fun runsAlone(test: String) =
        Regex("""\bFakeClock\((?!false\))|setIsAutoAdvancing\(true|\brun(Main)?LooperUntil\b""")
            .containsMatchIn(SourceText.squeeze(test))

    @Test fun aClockThatTheTestMovesIsToldFromOneThatMovesByItself() {
        assertTrue(runsAlone("val clock = FakeClock(true)"))
        assertTrue(runsAlone("FakeClock( /* initialTimeMs= */ 0, true)"))
        assertTrue(runsAlone("FakeClock.Builder().setIsAutoAdvancing(true).build()"))
        assertTrue(runsAlone("RobolectricUtil.runMainLooperUntil { currentPosition >= end }"))
        assertFalse(runsAlone("val clock = FakeClock(false)"))
        assertFalse(runsAlone("clock.until(\"the end\") { currentPosition >= end }"))
    }

    // The run helper of Media3 looks at the main thread without a pause, see handleCommands.
    @Test fun noTestWaitsForAPlayerWithoutARest() {
        val spins = Regex("""\bTestPlayerRunHelper\b""")
        assertEquals(
            "These tests wait with the run helper of Media3. handleCommands does the same.",
            emptyList<String>(),
            tests.filter { spins.containsMatchIn(SourceText.code(it.readText())) }.map { it.name }
        )
    }

    @Test fun noPlayerOfATestRunsBesideTheTest() {
        assertTrue("Only ${tests.size} files are found", tests.size >= 100)
        assertEquals(
            "These tests let the player run beside them. PlayerClock and PlayerHarness move it.",
            emptyList<String>(),
            tests.filter { runsAlone(it.readText()) }.map { it.name }
        )
    }
}
