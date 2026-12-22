package io.github.yyan115.opentune

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VideoStateKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    // The video player may be used on the main thread only. The default dispatcher of the rule runs
    // the effects of a composition on the thread of the test, where the effects of the video fail,
    // so this test runs them on the dispatcher that the old rule used.
    @OptIn(ExperimentalCoroutinesApi::class)
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>(
        effectContext = UnconfinedTestDispatcher()
    )

    @get:Rule(order = 1)
    val closedKeyboard = ClosedKeyboard()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    @After fun close() {
        compose.runOnIdle { model.closeVideo() }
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

    @Test fun aTestReadsThePositionAndThePlayingStateOfTheVideo() {
        val state = showVideo().config.getOrNull(VideoStateKey)
        assertNotNull("The video has no state for tests", state)
        assertEquals(false, state!!.playing)
        assertEquals(0L, state.position)
    }
}
