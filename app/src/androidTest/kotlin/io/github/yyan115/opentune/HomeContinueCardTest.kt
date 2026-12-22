package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AiGate
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.ListenScreen
import io.github.yyan115.opentune.ui.LocalAiGate
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The card "Continue listening" of Home shows the last track that may play. While the listener does
 * not allow AI content, a track that TIDAL marks as AI-generated is passed over, and a listener
 * whose last tracks are all marked has no card and still sees the list of what they played.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class HomeContinueCardTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val card = "CONTINUE LISTENING"

    private fun played(marked: Set<Int>) = (1..5).map {
        Track(
            "home$it",
            "Home song $it",
            "Home artist",
            "Album",
            "album",
            ai = it in marked,
            localUri = "content://home/$it"
        )
    }

    private fun show(recent: List<Track>, aiAllowed: Boolean) {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        // Without a connection Home shows what is on the device, so the test needs no service.
        val state = AppState(
            settings = Settings(welcomeDone = true, offline = true),
            recent = recent,
            local = recent,
            library = Fixtures.library
        )
        compose.setContent {
            OpenTuneTheme("light") {
                CompositionLocalProvider(LocalAiGate provides AiGate(aiAllowed)) {
                    ListenScreen(state, model, {}, {}, {}, {}, {}, {})
                }
            }
        }
        compose.waitForIdle()
    }

    private val screen = androidx.compose.runtime.mutableStateOf(
        androidx.compose.ui.unit.DpSize(412.dp, 915.dp)
    )

    /** Shows Home once, at the size that [screen] holds. */
    private fun showHome() {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val recent = played(marked = emptySet())
        val state = AppState(
            settings = Settings(welcomeDone = true, offline = true),
            recent = recent,
            local = recent
        )
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(screen.value)) {
                OpenTuneTheme("light") {
                    CompositionLocalProvider(LocalAiGate provides AiGate(true)) {
                        ListenScreen(state, model, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
    }

    /**
     * The cover of the card at a screen of [width] by [height] dp, as shares of the width and the
     * height of the screen. The override reaches a size by changing the density, so the cover is
     * measured against the screen in pixels, not converted to dp.
     */
    private fun cover(width: Int, height: Int): Pair<Float, Float> {
        compose.runOnIdle { screen.value = androidx.compose.ui.unit.DpSize(width.dp, height.dp) }
        compose.waitForIdle()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val bounds = compose.onNodeWithTag("continue-cover").fetchSemanticsNode().boundsInRoot
        return bounds.width / root.width to bounds.height / root.height
    }

    // Fixes: Continue listening cover filling the screen on tablets and foldables
    @Test fun onATabletOrAnOpenFoldableTheCoverLeavesRoomForTheRestOfHome() {
        showHome()
        for ((width, height) in listOf(
            800 to 1280,
            1280 to 800,
            841 to 701,
            673 to 841,
            600 to 960
        )) {
            val share = cover(width, height).second
            assertTrue(
                "At $width x $height dp the cover takes ${(share * 100).toInt()}% of the height",
                share <= 0.35f
            )
        }
    }

    @Test fun onAPhoneHeldUprightTheCoverStillSpansTheScreen() {
        showHome()
        for ((width, height) in listOf(360 to 640, 412 to 915)) {
            assertEquals(
                "At $width x $height dp",
                (width - 48f) / width,
                cover(width, height).first,
                0.01f
            )
        }
    }

    @Test fun theCardShowsTheLastTrackWhileAiContentIsAllowed() {
        show(played(marked = setOf(1)), aiAllowed = true)
        compose.onNodeWithText(card).assertExists()
        compose.onAllNodesWithText("Home song 1").assertCountEquals(1)
        compose.onAllNodesWithTag("ai-blocked", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun theCardPassesOverAMarkedTrackWhileAiContentIsNotAllowed() {
        show(played(marked = setOf(1)), aiAllowed = false)
        compose.onNodeWithText(card).assertExists()
        // The second track is on the card, and the marked one is the first row of the list of what
        // was played, greyed out.
        compose.onAllNodesWithText("Home song 2").assertCountEquals(1)
        compose.onNodeWithText("Recently played").assertExists()
        compose.onAllNodesWithText("Home song 1").onFirst().assertExists()
        assert(
            compose.onAllNodesWithTag(
                "ai-blocked",
                useUnmergedTree = true
            ).fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test fun thereIsNoCardWhenEveryLastTrackIsMarkedAndTheListOfThemStays() {
        show(played(marked = setOf(1, 2, 3, 4, 5)), aiAllowed = false)
        compose.onAllNodesWithText(card).assertCountEquals(0)
        compose.onAllNodesWithText("Nothing played yet").assertCountEquals(0)
        compose.onNodeWithText("Recently played").assertExists()
        compose.onAllNodesWithText("Home song 1").onFirst().assertExists()
    }

    @Test fun aListenerWhoPlayedNothingStillReadsThatNothingWasPlayed() {
        show(emptyList(), aiAllowed = false)
        compose.onNodeWithText("Nothing played yet").assertExists()
        compose.onAllNodesWithText(card).assertCountEquals(0)
    }
}
