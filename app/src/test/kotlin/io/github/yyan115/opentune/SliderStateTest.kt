package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Slider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.ui.rememberSliderStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A slider with rememberSliderStateOf shows the value of its caller and none of its own. The
 * position of a song or a video and the level of a band all change from outside the slider.
 */
@RunWith(RobolectricTestRunner::class)
class SliderStateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var value by mutableFloatStateOf(20f)
    private var range by mutableStateOf(0f..100f)
    private val told = mutableListOf<Float>()
    private var ends = 0

    /** Shows the slider. With [follows] the caller takes each value that a finger asks for. */
    private fun show(follows: Boolean = true) = compose.setContent {
        Slider(
            rememberSliderStateOf(value, range),
            {
                told += it
                if (follows) value = it
            },
            Modifier.width(200.dp).testTag("slider"),
            onValueChangeFinished = { ends++ }
        )
    }

    private val slider get() = compose.onNodeWithTag("slider")

    private fun shown(): ProgressBarRangeInfo {
        compose.waitForIdle()
        return slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
    }

    private fun assertShown(message: String, expected: Float) =
        assertEquals(message, expected, shown().current, 0.01f)

    /**
     * Puts a finger near the left end, takes it past the distance from which a move is a drag, and
     * moves it right in three steps. The finger stays down.
     */
    private fun dragRight(afterEachStep: () -> Unit) {
        slider.performTouchInput {
            down(Offset(width * 0.1f, centerY))
            moveBy(Offset(viewConfiguration.touchSlop * 2, 0f))
        }
        repeat(3) {
            slider.performTouchInput { moveBy(Offset(width / 4f, 0f)) }
            afterEachStep()
        }
    }

    @Test fun aValueFromOutsideMovesTheSlider() {
        show()
        assertShown("At first", 20f)
        compose.runOnIdle { value = 70f }
        assertShown("After the caller moved it", 70f)
    }

    @Test fun aValueOutsideTheRangeStopsAtItsEnd() {
        value = 150f
        show()
        assertShown("Above the range", 100f)
        compose.runOnIdle { value = -5f }
        assertShown("Below the range", 0f)
    }

    /** The next song is longer, or the bands of another output take more. */
    @Test fun aNewRangeComesWithItsValue() {
        show()
        compose.runOnIdle {
            range = 0f..300f
            value = 250f
        }
        assertEquals("The range", 0f..300f, shown().range)
        assertShown("The value in it", 250f)
    }

    // The length of a song is known in full only when its stream is there.
    @Test fun aRangeThatArrivesDuringADragKeepsTheFingerWhereItIs() {
        show()
        dragRight {}
        val before = told.last()
        compose.runOnIdle { range = 0f..101f }
        compose.waitForIdle()
        slider.performTouchInput {
            moveBy(Offset(2f, 0f))
            up()
        }
        compose.waitForIdle()
        assertTrue("The finger was at $before and is told as ${told.last()}", told.last() >= before)
        assertEquals("The new range comes when the finger lifts", 0f..101f, shown().range)
    }

    @Test fun aDragIsToldToTheCallerAndMovesNothingByItself() {
        show(follows = false)
        val asked = mutableListOf<Float>()
        dragRight {
            assertShown("While the finger moves", 20f)
            asked += told.last()
        }
        assertEquals("Each step asks for more: $asked", asked.sorted().distinct(), asked)
    }

    @Test fun theSliderFollowsTheCallerWhileAFingerDragsIt() {
        show()
        val seen = mutableListOf<Float>()
        dragRight {
            assertShown("Where the finger asked for, $told", told.last())
            seen += shown().current
        }
        assertEquals("Each step goes further right: $seen", seen.sorted().distinct(), seen)
    }

    /** The player takes the position of the song again when the finger lifts. */
    @Test fun afterADragTheSliderShowsTheValueOfTheCallerAgain() {
        show()
        dragRight { }
        slider.performTouchInput { up() }
        compose.runOnIdle { assertEquals("The end of the drag is told once", 1, ends) }
        compose.runOnIdle { value = 10f }
        assertShown("After the drag", 10f)
    }
}
