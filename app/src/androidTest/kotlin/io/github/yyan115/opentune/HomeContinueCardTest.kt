package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The card "Continue listening" of Home shows the last track that may play. While the listener does not allow AI content, a track that TIDAL marks
 * as AI-generated is passed over, and a listener whose last tracks are all marked has no card and still sees the list of what they played.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class HomeContinueCardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val card = "CONTINUE LISTENING"

    private fun played(marked: Set<Int>) = (1..5).map { Track("home$it", "Home song $it", "Home artist", "Album", "album", ai = it in marked, localUri = "content://home/$it") }

    private fun show(recent: List<Track>, aiAllowed: Boolean) {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        // Without a connection Home shows what is on the device, so the test needs no service.
        val state = AppState(settings = Settings(welcomeDone = true, offline = true), recent = recent, local = recent)
        compose.setContent { OpenTuneTheme("light") { CompositionLocalProvider(LocalAiGate provides AiGate(aiAllowed)) { ListenScreen(state, model, {}, {}, {}, {}, {}, {}) } } }
        compose.waitForIdle()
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
        // The second track is on the card, and the marked one is the first row of the list of what was played, greyed out.
        compose.onAllNodesWithText("Home song 2").assertCountEquals(1)
        compose.onNodeWithText("Recently played").assertExists()
        compose.onAllNodesWithText("Home song 1").onFirst().assertExists()
        assert(compose.onAllNodesWithTag("ai-blocked", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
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
