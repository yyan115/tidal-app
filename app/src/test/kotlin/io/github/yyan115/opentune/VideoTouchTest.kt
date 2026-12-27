package io.github.yyan115.opentune

import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import io.github.yyan115.opentune.ui.VideoActions
import io.github.yyan115.opentune.ui.VideoLook
import io.github.yyan115.opentune.ui.VideoPage
import io.github.yyan115.opentune.ui.rememberVideoControls
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A video lies over the page that it was opened from. The picture of a wide video leaves most of an
 * upright phone black, and a touch there, or on a text, is no touch for the page below.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class VideoTouchTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()
    private val open = mutableStateOf(true)
    private var touchesBelow = 0

    private fun draw() = screen.setContent {
        Box(Modifier.fillMaxSize().clickable { touchesBelow++ })
        if (open.value) {
            val controls = rememberVideoControls("video", plays = false)
            VideoPage(
                VideoLook(TITLE, position = 61_000, duration = 215_000),
                VideoActions(onSmallWindow = {}),
                controls.shown,
                controls.tap(TITLE)
            ) {
                // The picture takes the touches on it, as the view of the player does.
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(16f / 9).pointerInput(Unit) {}
                            .testTag("picture")
                    )
                }
            }
        }
    }

    private fun screenReader(on: Boolean) = screen.runOnIdle {
        shadowOf(screen.activity.getSystemService(AccessibilityManager::class.java))
            .setTouchExplorationEnabled(on)
    }

    private fun middleOf(text: String) =
        screen.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center

    /** The parts of the video that are no button, in the order from the top. */
    private fun places(): Map<String, Offset> {
        val picture = screen.onNodeWithTag("picture", useUnmergedTree = true).fetchSemanticsNode()
            .boundsInRoot
        return mapOf(
            "the title" to middleOf(TITLE),
            "above the picture" to Offset(picture.center.x, picture.top * 0.7f),
            "below the picture" to Offset(picture.center.x, picture.bottom + picture.top * 0.3f),
            "the time" to middleOf("1:01"),
            "the length" to middleOf("3:35")
        )
    }

    /** The places at which a touch reaches the page below. */
    private fun reached(places: Map<String, Offset>) = places.filterValues { at ->
        val before = touchesBelow
        screen.onRoot().performTouchInput { click(at) }
        screen.waitForIdle()
        touchesBelow > before
    }.keys

    @Test fun noTouchOnAVideoReachesThePageBelowIt() {
        draw()
        val places = places()
        for (on in listOf(true, false)) {
            screenReader(on)
            assertEquals("With a screen reader: $on", emptySet<String>(), reached(places))
        }
        open.value = false
        screen.waitForIdle()
        assertEquals("Without the video", places.keys, reached(places))
    }

    private companion object {
        const val TITLE = "A video · Artist"
    }
}
