package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.ui.VideoSeekBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The seek bar of a music video shows where the video is and asks for the place of a finger. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class VideoSeekBarTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var position by mutableLongStateOf(10_000)
    private var duration by mutableLongStateOf(100_000)
    private val sought = mutableListOf<Long>()

    private fun show() = compose.setContent {
        VideoSeekBar(
            position,
            duration,
            {
                sought += it
                position = it
            },
            Modifier.width(200.dp).testTag("bar")
        )
    }

    private val bar get() = compose.onNodeWithTag("bar")

    /**
     * Moves a finger to the right over the middle of the bar. What a screen reader gets as the
     * bounds is wider than the part that takes a finger, so the finger stays well inside.
     */
    private fun drag() {
        bar.performTouchInput { swipeRight(startX = width * 0.25f, endX = width * 0.75f) }
    }

    private fun shown(): Float {
        compose.waitForIdle()
        return bar.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
    }

    @Test fun theBarFollowsTheVideo() {
        show()
        assertEquals("At first", 10_000f, shown(), 0.5f)
        compose.runOnIdle { position = 40_000 }
        assertEquals("After the video played on", 40_000f, shown(), 0.5f)
    }

    @Test fun aPositionPastTheEndStopsAtTheEnd() {
        position = 200_000
        show()
        assertEquals(100_000f, shown(), 0.5f)
    }

    @Test fun aDragAsksForThePlaceOfTheFingerAndTheBarStaysThere() {
        show()
        drag()
        compose.runOnIdle { assertTrue("Sought $sought", sought.last() in 60_000..90_000) }
        assertEquals("The bar", sought.last().toFloat(), shown(), 0.5f)
    }

    @Test fun aVideoWithoutALengthCannotBeSought() {
        duration = 0
        position = 0
        show()
        bar.assertIsNotEnabled()
        drag()
        compose.runOnIdle { assertEquals(emptyList<Long>(), sought) }
    }
}
