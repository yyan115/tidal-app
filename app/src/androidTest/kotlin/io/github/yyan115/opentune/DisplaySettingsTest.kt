package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.DisplaySettings.Edge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** What the rule puts back on a phone whose system interface takes no change of an edge. */
@RunWith(AndroidJUnit4::class)
class DisplaySettingsTest {
    /** Puts the phone back in every case. */
    @get:Rule(order = -3)
    val display = DisplaySettings()

    private var stuck = false

    /** From the moment that it is [stuck], the edge on the screen is another one than the mode. */
    private fun phone(command: String): String = when {
        !stuck || "cmd overlay" !in command -> ScreenOverride.shell(command)
        "list" in command -> "[x] ${otherEdge().overlay}"
        else -> ""
    }

    private fun otherEdge() =
        if (read("secure navigation_mode") == "2") Edge.BUTTONS else Edge.GESTURES

    private fun read(setting: String) = ScreenOverride.shell("settings get $setting").trim()

    /** Android 10 writes the usual size when the setting is deleted. */
    private fun textAndNight() = listOf(
        read("system font_scale").replace("null", "1.0"),
        ScreenOverride.shell("cmd uimode night").trim()
    )

    @Test fun theTextSizeAndTheNightAreBackAlsoWhenAnEdgeDoesNotComeBack() {
        val before = textAndNight()
        // No change of an edge reaches this phone, so there is no bar to wait for.
        val rule = DisplaySettings(::phone, waitMs = 500, settle = { it() })
        val test = object : Statement() {
            override fun evaluate() {
                rule.scale("1.3")
                rule.night("no" in before.last())
                before.zip(textAndNight()).forEach { (was, now) -> assertNotEquals(was, now) }
                stuck = true
            }
        }
        val failure = assertThrows(IllegalStateException::class.java) {
            rule.apply(test, Description.EMPTY).evaluate()
        }
        assertEquals(
            "The system interface did not take the change",
            failure.message?.substringBefore(':')
        )
        assertEquals(before, textAndNight())
    }

    @Test fun aChangeThatLeavesNoWindowWithTheFocusFailsTheTestThatMadeIt() {
        val before = textAndNight()
        val rule = DisplaySettings(
            { command ->
                if (command.startsWith("dumpsys window")) {
                    "  mCurrentFocus=null"
                } else {
                    ScreenOverride.shell(command)
                }
            },
            // The night comes back with the usual wait, which a slow phone needs.
            focusWaitMs = 500
        )
        val test = object : Statement() {
            override fun evaluate() = rule.night("no" in before.last())
        }
        val failure = assertThrows(IllegalStateException::class.java) {
            rule.apply(test, Description.EMPTY).evaluate()
        }
        assertEquals("No window has the focus after the change of the display", failure.message)
        assertEquals(before, textAndNight())
    }

    /**
     * The system interface of Android 12 ended when the turn, the size of the text and the edges
     * were put back one right after the other.
     */
    @Test fun theSystemInterfaceStaysWhenATurnWithLargeTextIsPutBack() {
        fun systemInterface() = SystemBarWindows.processes().single { "systemui" in it }
        val before = systemInterface()
        val rule = DisplaySettings()
        // The test itself waits for the bars, so that only the clean-up is tried.
        val test = object : Statement() {
            override fun evaluate() {
                SystemBarWindows.settleAfter { rule.scale("1.3") }
                rule.turn(1)
                SystemBarWindows.awaitTheMakers()
            }
        }
        rule.apply(test, Description.EMPTY).evaluate()
        SystemBarWindows.awaitTheMakers()
        assertEquals(before, systemInterface())
    }

    /** The tests of the strip behind the buttons change the night right after the edge. */
    @Test fun theSystemInterfaceStaysWhenTheNightComesRightAfterAnEdge() {
        DisplaySettings.noButtons.let { assumeTrue(it, it == null) }
        fun systemInterface() = SystemBarWindows.processes().single { "systemui" in it }
        val before = systemInterface()
        display.show(otherEdge())
        SystemBarWindows.settleAfter { display.night("no" in textAndNight().last()) }
        assertEquals(before, systemInterface())
    }
}
