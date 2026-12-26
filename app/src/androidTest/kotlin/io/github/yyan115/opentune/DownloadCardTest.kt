package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadTransfer
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DownloadCard
import io.github.yyan115.opentune.ui.DownloadQueueState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OnDeviceScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.appThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The card of the downloads is the one entry to the queue in the list of what is on the device, in
 * every state of the queue.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadCardTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val songs = listOf(
        Track(
            "tidal:0",
            "A Long Song Title That Does Not Fit On One Line Of The Card",
            "Artist",
            "Album"
        )
    ) + (1..19).map { Track("tidal:$it", "Song $it", "Artist", "Album") }
    private var opened = 0

    /**
     * A queue with the download that transfers at its head, then the downloads that wait, then the
     * downloads that failed.
     */
    private fun queue(
        transferring: Int,
        waiting: Int,
        failed: Int,
        percent: Int = 52
    ): DownloadQueueState {
        val open = transferring + waiting
        return DownloadQueueState(
            songs.take(open + failed).mapIndexed { index, song ->
                Download(song, failed = index >= open)
            },
            if (transferring == 1) {
                DownloadTransfer(songs[0].id, percent)
            } else {
                null
            }
        )
    }

    private fun stateOf(downloads: DownloadQueueState, onWifiOnly: Boolean = true) = AppState(
        signedIn = true,
        settings = Settings(welcomeDone = true, downloadOnWifi = onWifiOnly),
        downloads = downloads
    )

    private fun show(state: AppState, themeId: String = "dark", fontScale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale)
            ) {
                OpenTuneTheme(themeId) {
                    DownloadCard(state.downloads, state.settings.downloadOnWifi) { opened++ }
                }
            }
        }
    }

    private val bars get() = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
        useUnmergedTree = true
    )

    @Test fun theCardNamesTheTrackAndTheProgress() {
        show(stateOf(queue(1, 0, 0, percent = 42)))
        compose.onNodeWithText("Downloading · 42%").assertIsDisplayed()
        compose.onNodeWithText(songs[0].title).assertIsDisplayed()
        compose.onNode(
            hasProgressBarRangeInfo(ProgressBarRangeInfo(.42f, 0f..1f)),
            useUnmergedTree = true
        ).assertExists()
    }

    @Test fun theCardCountsTheDownloadsThatWaitAndTheDownloadsThatFailed() {
        show(stateOf(queue(1, 3, 1, percent = 10)))
        compose.onNodeWithText("Downloading · 10% · 3 waiting · 1 failed").assertIsDisplayed()
    }

    @Test fun theCardSaysNothingAboutWaitingOrFailedDownloadsWhenThereAreNone() {
        show(stateOf(queue(1, 0, 0, percent = 10)))
        compose.onAllNodesWithText("waiting", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("failed", substring = true).assertCountEquals(0)
    }

    @Test fun whileNothingTransfersTheCardNamesTheNextDownloadAndKeepsItsBar() {
        show(stateOf(queue(0, 4, 0)))
        compose.onNodeWithText(songs[0].title).assertIsDisplayed()
        compose.onNodeWithText("Queued · Wi-Fi only · 3 waiting").assertIsDisplayed()
        compose.onNode(
            hasProgressBarRangeInfo(ProgressBarRangeInfo(0f, 0f..1f)),
            useUnmergedTree = true
        ).assertExists()
    }

    @Test fun whileTheQueueStandsStillTheCardSaysWhyAndATransferTakesTheReasonAway() {
        val reason = "problem:SESSION_EXPIRED:401"
        val held = listOf(Download(songs[0], error = reason), Download(songs[1]))
        val shown = mutableStateOf(DownloadQueueState(held))
        compose.setContent {
            OpenTuneTheme("dark") { DownloadCard(shown.value, true) { opened++ } }
        }
        compose.onNodeWithText("Your TIDAL session expired. Sign in again. · 1 waiting")
            .assertIsDisplayed()
        // The song is tried again, and the reason of before says nothing about now.
        shown.value = DownloadQueueState(held, DownloadTransfer(songs[0].id, 7))
        compose.onNodeWithText("Downloading · 7% · 1 waiting").assertIsDisplayed()
    }

    @Test fun aDownloadThatWaitsOnAnyNetworkIsQueued() {
        show(stateOf(queue(0, 2, 1), onWifiOnly = false))
        compose.onNodeWithText("Queued · 1 waiting · 1 failed").assertIsDisplayed()
    }

    @Test fun whenOnlyFailedDownloadsAreLeftTheCardNamesTheQueueAndHasNoBar() {
        show(stateOf(queue(0, 0, 2)))
        compose.onNodeWithText("Download queue").assertIsDisplayed()
        compose.onNodeWithText("2 failed").assertIsDisplayed()
        bars.assertCountEquals(0)
    }

    @Test fun aTapOpensTheQueue() {
        show(stateOf(queue(1, 1, 0)))
        compose.onNodeWithTag("download-card").performClick()
        assertEquals(1, opened)
    }

    /** The words of the card for a queue of [queue]. */
    private fun words(transferring: Int, waiting: Int, failed: Int) = listOfNotNull(
        if (transferring == 1) {
            "Downloading · 52%"
        } else if (waiting > 0) {
            "Queued · Wi-Fi only"
        } else {
            null
        },
        (transferring + waiting - 1).takeIf { it > 0 }?.let { "$it waiting" },
        failed.takeIf { it > 0 }?.let { "$it failed" }
    ).joinToString(" · ")

    @Test fun theListHasOneEntryToTheQueueInEveryMixOfDownloads() {
        val shown = mutableStateOf(stateOf(queue(0, 0, 0)))
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.setContent {
            OpenTuneTheme("dark") {
                OnDeviceScreen(shown.value, model, {
                }, {}, {}, {}, onOpenQueue = { opened++ }, onMenu = {})
            }
        }
        for (transferring in 0..1) {
            for (waiting in listOf(0, 1, 3)) {
                for (failed in 0..2) {
                    val name = "$transferring transferring, $waiting waiting, $failed failed"
                    compose.runOnIdle {
                        shown.value = stateOf(queue(transferring, waiting, failed))
                        opened = 0
                    }
                    compose.waitForIdle()
                    val empty = transferring + waiting + failed == 0
                    assertEquals(
                        "$name: the number of download cards",
                        if (empty) 0 else 1,
                        compose.onAllNodesWithTag("download-card").fetchSemanticsNodes().size
                    )
                    if (!empty) {
                        compose.onNodeWithTag(
                            "download-card"
                        ).assert(hasText(words(transferring, waiting, failed)))
                    }
                    // Every control of the list is pressed. The queue opens from one of them and
                    // from no other.
                    val controls = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
                    compose.runOnUiThread {
                        controls.forEach {
                            val _ = it.config[SemanticsActions.OnClick].action?.invoke()
                        }
                    }
                    compose.waitForIdle()
                    assertEquals(
                        "$name: the number of controls that open the queue",
                        if (empty) 0 else 1,
                        opened
                    )
                }
            }
        }
    }

    @Test fun theCardCanBeReadInEveryThemeAndAtTheLargestTextSize() {
        val theme = mutableStateOf(appThemes.first().id)
        val state = stateOf(queue(1, 12, 3, percent = 64))
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 2f)
            ) { OpenTuneTheme(theme.value) { DownloadCard(state.downloads, true) { } } }
        }
        for (item in appThemes) {
            theme.value = item.id
            compose.waitForIdle()
            val problems = Readability.problems(compose)
            assertTrue("The card is hard to read in ${item.id}: $problems", problems.isEmpty())
        }
        compose.onNodeWithText("Downloading · 64% · 12 waiting · 3 failed").assertIsDisplayed()
    }

    @Test fun theBarHasNoDotAtItsEnd() {
        show(stateOf(queue(1, 0, 0, percent = 40)))
        compose.waitForIdle()
        val image = compose.onNode(
            hasProgressBarRangeInfo(ProgressBarRangeInfo(.4f, 0f..1f)),
            useUnmergedTree = true
        ).captureToImage().asAndroidBitmap()
        val y = image.height / 2
        // The part of the track that is not filled has one colour from its middle to its end. A dot
        // at the end would break it.
        val middle = image.getPixel((image.width * 0.7f).toInt(), y)
        val end = image.getPixel(image.width - 3, y)
        assertEquals("The end of the bar is the colour of the rest of the track", middle, end)
    }
}
