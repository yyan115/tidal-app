package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The handle under the cursor of a text field is a window of its own, which Android draws over everything. It belongs to the field, so it is gone
 * while a video or the full player covers the field.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TextFieldCoveredTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = 1)
    val closedKeyboard = ClosedKeyboard()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private val handle =
        SemanticsMatcher("the handle of a cursor") { node ->
            node.config.any {
                it.key.name ==
                    "SelectionHandleInfo"
            }
        }
    private fun handles() = compose.onAllNodes(handle).fetchSemanticsNodes().size

    @After fun close() {
        compose.runOnIdle {
            model.closeVideo()
            model.search("")
        }
    }

    /** Types into the search field and taps the text, which puts the handle under the cursor. */
    private fun typeAndTap() {
        compose.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("Search")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(hasText("Search"))[0].performClick()
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInput("maroon")
        field.performClick()
        compose.waitUntil(5_000) { handles() == 1 }
        field.assertIsFocused()
    }

    // Fixes: Text cursor handle of the search field staying on top of a playing video
    @Test fun theHandleOfTheSearchFieldIsGoneWhileAVideoPlays() {
        typeAndTap()
        compose.runOnIdle {
            model.open(Release("55", "A video", "Artist", type = ReleaseType.VIDEO))
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("video-player")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals("Handles on top of the video", 0, handles())
        assertEquals(
            "The video has no other window above it",
            1,
            compose.onAllNodes(isRoot()).fetchSemanticsNodes().size
        )
        compose.runOnIdle { model.closeVideo() }
        compose.waitForIdle()
        assertTrue(
            "The words of the search are still there",
            compose.onAllNodes(
                hasText("maroon") and hasSetTextAction()
            ).fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test fun theHandleOfTheSearchFieldIsGoneWhileTheFullPlayerIsOpen() {
        val file = File(app.filesDir, "covered-field.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        val song = Track(
            "local:covered-field",
            "Covered Field",
            "Field test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000
        ).also(app.library::save)
        compose.runOnIdle { model.play(listOf(song)) }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        typeAndTap()
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("player-container")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals("Handles on top of the player", 0, handles())
    }
}
