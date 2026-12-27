package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.ui.VideoControls
import io.github.yyan115.opentune.ui.rememberVideoControls
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** How long the controls of a video stay on the screen after the last tap. */
@RunWith(RobolectricTestRunner::class)
class VideoControlsTimeTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    /** The time that Android recommends to a listener who needs longer to act, in milliseconds. */
    private var recommended = 0L
    private val android = object : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean
        ) = maxOf(originalTimeoutMillis, recommended)
    }
    private val plays = mutableStateOf(true)
    private lateinit var controls: VideoControls

    private fun show() = screen.setContent {
        CompositionLocalProvider(LocalAccessibilityManager provides android) {
            controls = rememberVideoControls("video", plays.value)
            Box(controls.tap("A video").size(100.dp).testTag("video"))
        }
    }

    /** The controls stay for [milliseconds] from now on, and not longer. */
    private fun assertTheyStayFor(milliseconds: Long, moment: String) {
        // The page hears of a tap when the main thread has nothing else to do.
        screen.waitForIdle()
        screen.mainClock.advanceTimeBy(milliseconds - 100)
        assertEquals("$moment, shortly before", true, controls.shown)
        screen.mainClock.advanceTimeBy(200)
        assertEquals("$moment, shortly after", false, controls.shown)
    }

    @Test fun theControlsStayForThreeAndAHalfSecondsAndATapBringsThemBack() {
        show()
        assertTheyStayFor(3_500, "At the start")
        screen.onNodeWithTag("video").performClick()
        assertTheyStayFor(3_500, "After a tap")
    }

    @Test fun aListenerWhoAskedAndroidForMoreTimeGetsIt() {
        recommended = 10_000
        show()
        assertTheyStayFor(10_000, "With ten seconds")
    }

    @Test fun theControlsOfAPausedVideoStay() {
        plays.value = false
        show()
        screen.mainClock.advanceTimeBy(60_000)
        assertEquals(true, controls.shown)
        screen.runOnIdle { plays.value = true }
        assertTheyStayFor(3_500, "After Play")
    }
}
