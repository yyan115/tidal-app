package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadTransfer
import io.github.yyan115.opentune.ui.DownloadCard
import io.github.yyan115.opentune.ui.DownloadQueueState
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The card of the downloads names the song that is downloaded, and says why a queue stands still
 * without asking the listener for something that the card does not offer.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaitingDownloadCardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val shown = mutableStateOf(DownloadQueueState())

    @Before fun show() = compose.setContent {
        OpenTuneTheme("dark") { DownloadCard(shown.value, false) {} }
    }

    private fun card(state: DownloadQueueState): String {
        compose.runOnIdle { shown.value = state }
        compose.waitForIdle()
        return compose.onNodeWithTag("download-card").fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString(" | ")
    }

    private fun song(number: Int) = Download(Track("$number", "Song $number", "Artist"))

    @Test fun aQueueThatStandsStillSaysWhyAndAsksForNoRetry() {
        val reasons = listOf(
            "interrupted" to "interrupted",
            "save" to "storage",
            "problem:HTTP_RATE_LIMIT:429" to "limiting",
            "problem:HTTP_SERVER:503" to "unavailable"
        )
        val said = reasons.map { (code, word) ->
            val text = card(DownloadQueueState(listOf(song(1).copy(error = code))))
            val asks = Regex("retry|try again", RegexOption.IGNORE_CASE).containsMatchIn(text)
            Triple(code, word in text, asks)
        }
        assertEquals(reasons.map { Triple(it.first, true, false) }, said)
    }

    @Test fun theCardNamesTheSongThatIsDownloaded() {
        val queue = listOf(song(1), song(2), song(3))
        val text = card(DownloadQueueState(queue, DownloadTransfer("2", 40)))
        assertEquals("Song 2 | Downloading · 40% · 2 waiting", text)
    }

    @Test fun theCardSaysWhyTheQueueStandsStillWhicheverSongHoldsTheReason() {
        val queue = listOf(song(1), song(2).copy(error = "save"))
        val text = card(DownloadQueueState(queue))
        assertEquals(true to true, ("Song 2" in text) to ("storage" in text))
    }
}
