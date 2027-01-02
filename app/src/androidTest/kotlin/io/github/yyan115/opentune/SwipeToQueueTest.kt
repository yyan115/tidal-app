package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.width
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** A swipe to the right on a track shows two buttons, and a long swipe plays the track next. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SwipeToQueueTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private lateinit var playing: Track
    private lateinit var tracks: List<Track>

    private fun local(id: String, title: String, uri: String) = Track(
        "local:swipe-$id",
        title,
        "Swipe test",
        "Local audio checks",
        durationMs = 30_000,
        localUri = uri,
        quality = "FLAC"
    )

    /** The songs are in the library before the screen starts, so its first reading has them. */
    @get:Rule(order = -1)
    val songs = object : ExternalResource() {
        override fun before() {
            val file = File(app.filesDir, "swipe-test.flac")
            InstrumentationRegistry.getInstrumentation().context.assets.open(
                "night-walk.flac"
            ).use { input -> file.outputStream().use(input::copyTo) }
            val uri = Uri.fromFile(file).toString()
            playing = local("now", "Swipe Playing", uri)
            tracks = listOf(
                local("a", "Swipe Alpha", uri),
                local("b", "Swipe Beta", uri),
                local("c", "Swipe Gamma", uri)
            )
            (tracks + playing).forEach(app.library::save)
        }
    }

    @Before fun showTheDeviceList() {
        compose.runOnIdle {
            model.settings { it.copy(theme = "dark", welcomeDone = true, offline = false) }
        }
        compose.awaitThePlayer(model)
        compose.runOnIdle { model.play(listOf(playing)) }
        compose.waitUntil(15_000) { model.state.value.playback.queue.size == 1 }
        compose.waitUntil(10_000) {
            model.state.value.local.count { it.title.startsWith("Swipe ") } == 4
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Swipe Alpha"))
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        (tracks + playing).forEach { app.library.removeLocal(it.id) }
    }

    /**
     * Swipes the row of [title] to the right by [distance], or over the whole width of the screen
     * when no distance is given. The buttons behind a row have a fixed width, so a share of the
     * width of a tablet would be a long swipe.
     */
    private fun swipeRow(title: String, distance: Dp? = null) {
        compose.onNodeWithTag("device-list").performScrollToNode(hasText(title))
        val text = compose.onNode(hasText(title)).fetchSemanticsNode().boundsInRoot
        val y = text.center.y
        val length = distance?.let { with(compose.density) { it.toPx() } }
        compose.onRoot().performTouchInput {
            if (length == null) {
                swipe(Offset(width * .03f, y), Offset(width * .97f, y), 500)
            } else {
                swipe(Offset(text.left, y), Offset(text.left + length, y), 500)
            }
        }
        compose.waitForIdle()
    }

    private companion object {
        /** Past half of the two buttons, which are 176 dp wide together, and short of their end. */
        val SHORT = 126.dp
        val TOO_SHORT = 11.dp
    }

    private fun queue() = model.state.value.playback.queue.map(Track::title)

    @Test fun aShortSwipeShowsTheTwoButtonsAndAddToQueueAddsTheTrack() {
        swipeRow("Swipe Alpha", SHORT)
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("Play next") and hasClickAction()).assertIsDisplayed()
        compose.onNode(hasText("Add to queue") and hasClickAction()).performClick()
        compose.waitUntilWhileThePhoneRuns { queue() == listOf("Swipe Playing", "Swipe Alpha") }
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun thePlayNextButtonGoesAheadOfTheTracksAddedBefore() {
        swipeRow("Swipe Alpha", SHORT)
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("Add to queue") and hasClickAction()).performClick()
        compose.waitUntilWhileThePhoneRuns { queue().size == 2 }
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isEmpty()
        }
        swipeRow("Swipe Beta", SHORT)
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("Play next") and hasClickAction()).performClick()
        compose.waitUntilWhileThePhoneRuns {
            queue() ==
                listOf("Swipe Playing", "Swipe Beta", "Swipe Alpha")
        }
    }

    @Test fun aLongSwipePlaysTheTrackNextAndTheRowReturns() {
        swipeRow("Swipe Gamma")
        compose.waitUntilWhileThePhoneRuns { queue() == listOf("Swipe Playing", "Swipe Gamma") }
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Swipe Gamma").assertIsDisplayed()
    }

    @Test fun aTapOnAnOpenRowClosesItAndPlaysNothing() {
        swipeRow("Swipe Beta", SHORT)
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Swipe Beta").performClick()
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(
            "The tap did not start the track",
            "Swipe Playing",
            model.state.value.playback.track?.title
        )
        assertEquals(listOf("Swipe Playing"), queue())
    }

    @Test fun aSwipeThatStaysShortLeavesTheRowWhereItWas() {
        swipeRow("Swipe Alpha", TOO_SHORT)
        assertEquals(0, compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().size)
        assertEquals(listOf("Swipe Playing"), queue())
    }
}
