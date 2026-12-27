package io.github.yyan115.opentune

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VideoStateKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A screen reader speaks the state of the video overlay, and the position of the video changes
 * twice a second. So the overlay has no state description. The tests read the position and the
 * playing state from a key of their own, which Android does not give to a screen reader.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class VideoSpokenStateTest {
    @get:Rule(order = -5)
    val server = VideoServer()

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = 1)
    val closedKeyboard = ClosedKeyboard()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    @After fun close() {
        compose.runOnIdle { model.closeVideo() }
        // The screen lets go of the player here, on the main thread. What is left when the rule
        // ends runs on the thread of the test, which the player refuses.
        compose.waitForIdle()
    }

    private fun showVideo(): SemanticsNode {
        compose.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
            model.open(Release("55", "A video", "Artist", type = ReleaseType.VIDEO))
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("video-player")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        return compose.onNodeWithTag("video-player").fetchSemanticsNode()
    }

    private fun composed(view: View): List<View> =
        listOfNotNull(view.takeIf { it is RootForTest }) + (
            (view as? ViewGroup)?.let { group ->
                (0 until group.childCount).flatMap { composed(group.getChildAt(it)) }
            } ?: emptyList()
            )

    /** What Android gives to a screen reader for [node]. */
    private fun spoken(node: SemanticsNode): AccessibilityNodeInfoCompat {
        val view = composed(compose.activity.window.decorView).single()
        val info = checkNotNull(view.accessibilityNodeProvider) { "The screen has no provider" }
            .createAccessibilityNodeInfo(node.id)
        return AccessibilityNodeInfoCompat.wrap(checkNotNull(info))
    }

    // Fixes: Screen reader reading a changing position text over a playing video
    @Test fun aScreenReaderGetsNoStateOfTheVideo() {
        val node = showVideo()
        val info = spoken(node)
        assertEquals("The video has a spoken state", null, info.stateDescription)
        assertFalse(
            "The video has spoken text: ${info.text} ${info.contentDescription}",
            "position=" in "${info.text} ${info.contentDescription}"
        )
        val ours = compose.onAllNodes(
            SemanticsMatcher("has the state text of the test") {
                it.config.getOrNull(SemanticsProperties.StateDescription)?.contains("=") == true
            }.and(hasTestTag("video-player").or(hasAnyAncestor(hasTestTag("video-player")))),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertEquals("These nodes of the video speak a text of the test", 0, ours.size)
    }

    /** Whether Android offers the control with this tag to a screen reader. */
    private fun offered(tag: String): Boolean {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return compose.runOnIdle {
            val view = composed(compose.activity.window.decorView).single()
            view.accessibilityNodeProvider?.createAccessibilityNodeInfo(node.id)
                ?.isClickable == true
        }
    }

    private fun state() = compose.onNodeWithTag("video-player").fetchSemanticsNode()
        .config[VideoStateKey]

    /**
     * A screen reader that explores by touch gets the controls of a video for as long as it plays,
     * and nothing of the page that the video covers.
     */
    // Fixes: Controls of a music video disappearing while a screen reader is on
    @Test fun aScreenReaderKeepsTheControlsAndReadsNothingBelowTheVideo() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val before = automation.serviceInfo.flags
        fun explore(flags: Int) {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
        try {
            explore(before or AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE)
            val manager = compose.activity.getSystemService(AccessibilityManager::class.java)
            compose.waitUntil(20_000) { manager.isTouchExplorationEnabled }
            compose.runOnIdle { model.settings { it.copy(welcomeDone = true) } }
            compose.waitUntil(20_000) { offered("nav-library") }
            tidal.video = server.serve(SongFiles.wav(16, 8_000, 8_000 * 60) { it % 1_000 })
            val _ = showVideo()
            compose.waitUntil(20_000) { state().position > 5_000 }
            for (name in listOf(R.string.video_close, R.string.video_pause)) {
                val label = compose.activity.getString(name)
                compose.onNodeWithContentDescription(label).assertIsDisplayed()
            }
            assertFalse("The page below is offered", offered("nav-library"))
        } finally {
            explore(before)
        }
    }

    @Test fun aTestReadsThePositionAndThePlayingStateOfTheVideo() {
        val state = showVideo().config.getOrNull(VideoStateKey)
        assertNotNull("The video has no state for tests", state)
        assertEquals(false, state!!.playing)
        assertEquals(0L, state.position)
    }
}
