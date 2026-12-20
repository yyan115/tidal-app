package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * A test that changes the screen leaves the screen of the run behind, not the screen that the
 * device was built with.
 */
@RunWith(AndroidJUnit4::class)
class ScreenOverrideTest {
    /**
     * Runs [body] with the screen that a run would set, and puts back what the device had before
     * this test.
     */
    private fun withTheScreenOfARun(size: String?, density: String?, body: () -> Unit) {
        val real = ScreenOverride.read()
        try {
            ScreenOverride.shell("wm size ${size ?: "reset"}")
            ScreenOverride.shell("wm density ${density ?: "reset"}")
            body()
        } finally {
            real.restore()
        }
    }

    private fun insideASmallScreen(body: () -> Unit) {
        SmallScreen().apply(
            object : Statement() {
                override fun evaluate() = body()
            },
            org.junit.runner.Description.EMPTY
        ).evaluate()
    }

    @Test fun theSmallScreenRuleGivesBackTheScreenOfTheRun() = withTheScreenOfARun(
        "600x1000",
        "200"
    ) {
        insideASmallScreen {
            assertEquals("480x854", ScreenOverride.read().size)
            assertEquals("240", ScreenOverride.read().density)
        }
        assertEquals("600x1000", ScreenOverride.read().size)
        assertEquals("200", ScreenOverride.read().density)
    }

    @Test fun theSmallScreenRuleLeavesNoSizeBehindOnADeviceWithItsOwnScreen() =
        withTheScreenOfARun(null, null) {
            insideASmallScreen { assertEquals("480x854", ScreenOverride.read().size) }
            assertNull(ScreenOverride.read().size)
            assertNull(ScreenOverride.read().density)
        }

    @Test fun whatWasReadIsPutBackAfterAnotherSizeWasSet() = withTheScreenOfARun(
        "600x1000",
        "200"
    ) {
        val before = ScreenOverride.read()
        ScreenOverride.shell("wm size 500x900")
        ScreenOverride.shell("wm density 180")
        before.restore()
        assertEquals("600x1000", ScreenOverride.read().size)
        assertEquals("200", ScreenOverride.read().density)
    }
}
