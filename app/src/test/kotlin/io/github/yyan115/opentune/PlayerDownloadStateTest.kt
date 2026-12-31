package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadTransfer
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DownloadQueueState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.NowPlayingScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PlaybackState
import io.github.yyan115.opentune.ui.PlayerSheet
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The download button of the player says Downloading for the song that arrives, and Queued for a
 * song that waits for its turn or for Wi-Fi.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerDownloadStateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val song = Track("1", "Night drive", "Artist", "Album", durationMs = 200_000)
    private val other = Track("2", "Other", "Artist")

    private fun state(transferred: Track?) = AppState(
        signedIn = true,
        playback = PlaybackState(queue = listOf(song)),
        playingTrackQueued = true,
        downloads = DownloadQueueState(listOf(Download(other), Download(song))).copy(
            transfer = transferred?.let { DownloadTransfer(it.id, 30) }
        )
    )

    /** The words of the button, and whether its sign turns. */
    private fun label(): String {
        compose.waitForIdle()
        val words = listOf("Queued", "Downloading").filter {
            compose.onAllNodes(hasText(it), useUnmergedTree = true).fetchSemanticsNodes()
                .isNotEmpty()
        }.joinToString()
        val turning = compose.onAllNodes(hasContentDescription("Loading"), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        return if (turning) "$words, turning" else words
    }

    // Fixes: Player saying Downloading for a song that waits for Wi-Fi or for its turn
    // Fixes the kind (table): Player saying Downloading for a song that waits for Wi-Fi or for its turn
    @Test fun theButtonSaysDownloadingOnlyForTheSongThatArrives() {
        val stage = PageStage(total = 1).also { it.connect() }
        val model = MainViewModel(stage.app)
        val shown = mutableStateOf(state(null))
        compose.setContent {
            OpenTuneTheme("dark") {
                val scope = rememberCoroutineScope()
                val sheet = remember { PlayerSheet(true, scope) }
                NowPlayingScreen(shown.value, model, sheet, {}, {}, {}, {})
            }
        }
        val labels = listOf("nothing runs" to null, "another runs" to other, "it runs" to song)
            .map { (name, transferred) ->
                compose.runOnIdle { shown.value = state(transferred) }
                name to label()
            }
        assertEquals(
            listOf(
                "nothing runs" to "Queued",
                "another runs" to "Queued",
                "it runs" to "Downloading, turning"
            ),
            labels
        )
    }
}
