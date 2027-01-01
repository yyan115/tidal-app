package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.ui.enterVideoPip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Android can go on reporting the small window after the app is back at full size. A video then has
 * its buttons, and leaving the app pauses it as at any other time.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class SmallWindowReportTest {
    private val screen = createAndroidComposeRule<ComponentActivity>()
    private val stage = VideoStage(screen)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(screen).around(stage)

    private fun buttons() = screen.onAllNodes(hasContentDescription("Close video"))
        .fetchSemanticsNodes().isNotEmpty()

    /** A tap on the video brings its buttons back when they are hidden. */
    private fun tapForTheButtons() {
        if (!buttons()) screen.onNodeWithTag("video-player").performClick()
    }

    /** The activity reports the small window, and Android never says that it is gone. */
    private fun reportTheSmallWindow() {
        val _ = screen.activityRule.scenario.onActivity { it.enterVideoPip() }
    }

    // Fixes: Music video without buttons after the screen turned on the way to the small window
    @Test fun aVideoThatOpensAfterAStaleReportHasItsButtons() {
        reportTheSmallWindow()
        stage.open()
        stage.untilItPlays()
        tapForTheButtons()
        assertEquals("The button that closes the video", true, buttons())
    }

    // Fixes the kind (table): Music video without buttons after the screen turned on the way to the small window
    @Test fun aVideoHasItsButtonsHoweverTheReportWentStale() {
        val ways = mapOf(
            "before the video opened" to {
                reportTheSmallWindow()
                stage.open()
            },
            "while it played" to {
                stage.open()
                stage.untilItPlays()
                stage.shrink(stops = false)
                stage.turn(on = false)
                stage.turn(on = true)
            }
        )
        val without = ways.filterValues { way ->
            way()
            stage.until("the video") { stage.state != null }
            tapForTheButtons()
            !buttons()
        }.keys
        assertEquals(emptySet<String>(), without)
    }

    @Test fun leavingTheAppWithAStaleReportPausesTheVideo() {
        reportTheSmallWindow()
        stage.open()
        stage.untilItPlays()
        stage.turn(on = false)
        stage.turn(on = true)
        stage.pass(2_000)
        assertFalse("The video was paused when the app was left", stage.state?.playing == true)
    }
}
