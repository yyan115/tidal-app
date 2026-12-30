package io.github.yyan115.opentune

import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every button on the page of a video does what it says, in each state of the video. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class VideoControlsTest {
    private val screen = createAndroidComposeRule<ComponentActivity>()
    private val stage = VideoStage(screen)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(screen).around(stage)

    private val position get() = checkNotNull(stage.state).position
    private val plays get() = stage.state?.playing == true

    private fun nodes(matcher: SemanticsMatcher): List<SemanticsNode> =
        screen.onAllNodes(matcher).fetchSemanticsNodes()

    private fun button(name: String) = nodes(hasContentDescription(name)).isNotEmpty()

    /** Presses a button. A tap on the video brings the controls back when they are hidden. */
    private fun press(name: String) {
        if (!button("Close video")) screen.onNodeWithTag("video-player").performClick()
        assertEquals("The button \"$name\" is there", true, button(name))
        screen.onNodeWithContentDescription(name).performClick()
    }

    private fun shows(text: Int) = nodes(hasText(screen.activity.getString(text))).isNotEmpty()

    // Fixes: Play button of a music video doing nothing after its end
    // Fixes the kind (table): Play button of a music video doing nothing after its end
    @Test fun aVideoThatIsOverStartsAgainAsOftenAsTheListenerWants() {
        stage.seconds = 3
        stage.open()
        repeat(3) { round ->
            stage.untilItPlays()
            stage.until("end ${round + 1}") { !plays && position > 2_500 }
            press("Play video")
        }
        stage.until("the beginning") { plays && position < 2_000 }
    }

    // Fixes: Pause not working while a song loads
    @Test fun aVideoThatStandsStillWhileItLoadsIsPausedByItsButton() {
        // The first bytes hold three seconds of sound, so the video then waits for the rest.
        stage.trickle = 96_000
        stage.seconds = 12
        stage.open()
        stage.until("the video stands still with a button to pause") {
            position > 0 && !plays && button("Pause video")
        }
        press("Pause video")
        stage.until("the button starts the video again") { button("Play video") }
        // A video that plays to its end offers the button of play as well.
        assertTrue("paused before its end, at $position", position < 11_000)
    }

    /** How a video can fail, the reason on the page, and the least place of the next try. */
    private class Failure(val fail: () -> Unit, val reason: Int, val place: Long = 0)

    private val failures = mapOf(
        "TIDAL names no address" to
            Failure({ stage.refusal = 503 }, R.string.error_http_server),
        "the server refuses the video" to
            Failure({ stage.fileRefusal = 503 }, R.string.video_error_play),
        "the connection breaks in the middle" to Failure({
            stage.breaks = true
            stage.fileRefusal = 503
        }, R.string.video_error_play, place = 5_000)
    )

    // Fixes: Play button of a music video doing nothing after the video failed
    // Fixes the kind (table): Play button of a music video doing nothing after the video failed
    @Test fun aVideoThatFailedIsTriedAgainAndGoesOnWhereItStopped() {
        stage.seconds = 20
        for ((name, failure) in failures) {
            failure.fail()
            stage.open()
            stage.until("$name: the reason") { shows(failure.reason) }
            val asked = stage.asked.size
            press("Play video")
            stage.until("$name: the reason of the next try") {
                stage.asked.size > asked && shows(failure.reason)
            }
            stage.refusal = null
            stage.fileRefusal = null
            press("Play video")
            stage.untilItPlays()
            assertTrue("$name: it goes on at $position", position >= failure.place)
            assertEquals("$name: the reason is gone", false, shows(failure.reason))
            stage.close()
        }
    }

    @Test fun aVideoInOfflineModeKeepsItsReasonAndAsksForNothing() {
        stage.open(offline = true)
        stage.until("the reason") { shows(R.string.video_error_offline) }
        press("Play video")
        stage.pass(milliseconds = 1_000)
        assertEquals("The reason", true, shows(R.string.video_error_offline))
        assertEquals("Requests for the address", emptyList<String>(), stage.asked.toList())
    }

    @Test fun aTapWhileAVideoLoadsChangesNothing() {
        stage.gate = CountDownLatch(1)
        stage.open()
        stage.until("the request") { stage.asked.isNotEmpty() }
        assertEquals("A button while the video loads", false, button("Play video"))
        repeat(2) { screen.onNodeWithTag("video-player").performClick() }
        stage.gate.countDown()
        stage.untilItPlays()
        assertEquals("Requests for the address", 1, stage.asked.size)
    }

    private fun screenReader(on: Boolean) = screen.runOnIdle {
        shadowOf(screen.activity.getSystemService(AccessibilityManager::class.java))
            .setTouchExplorationEnabled(on)
    }

    // Fixes: Controls of a music video disappearing while a screen reader is on
    // Fixes the kind (table): Controls of a music video disappearing while a screen reader is on
    @Test fun aListenerWithAScreenReaderKeepsEveryControl() {
        val names = listOf("Close video", "Pause video")
        for (before in listOf("while the controls show", "after they went")) {
            stage.open()
            stage.untilItPlays()
            if (before == "after they went") stage.pass(milliseconds = 10_000)
            screenReader(on = true)
            for (seconds in listOf(1, 4, 30)) {
                stage.pass(milliseconds = seconds * 1_000L)
                val gone = names.filterNot(::button)
                assertEquals("$before, $seconds s later", emptyList<String>(), gone)
            }
            val unnamed = nodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).filter {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == null &&
                    it.config.getOrNull(SemanticsProperties.Text) == null
            }
            assertEquals("$before: controls without a name", 0, unnamed.size)
            screenReader(on = false)
            stage.close()
        }
    }
}
