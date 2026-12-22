package io.github.yyan115.opentune

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.left
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.top
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.TestListenableWorkerBuilder
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The download queue has its own page, which shows a queue of any length, and a failed download can
 * be tried again or cleared.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadQueueTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val queue = EmptyDownloadQueue()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val track = Track("2200001", "Queued Song", "Queue Artist")

    @Before fun queueADownloadThatWaits() {
        // Nothing runs in offline mode, so the download stays in the queue for as long as a test
        // looks at it.
        compose.runOnIdle {
            model.settings {
                it.copy(theme = "dark", welcomeDone = true, offline = true, downloadOnWifi = true)
            }
        }
        app.downloads.list.add(listOf(Download(track)))
    }

    @After fun leaveOfflineMode() {
        queue.clear()
        app.settings.update { it.copy(offline = false) }
    }

    private fun openTheQueue() {
        // The queue opens from the card of the downloads, the one entry to it in the list of what
        // is on the device.
        val entry = hasTestTag("download-card")
        compose.waitUntil(10_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("device-list").performScrollToNode(entry)
        compose.onAllNodes(entry).onFirst().performClick()
        // The page slides in, and on a slow device the first frames after the tap show it outside
        // the screen.
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("download-queue").assertIsDisplayed() }.isSuccess
        }
    }

    @Test fun aTapOnTheNotificationOfADownloadOpensTheQueueFromAnotherPage() {
        val tap = runBlocking {
            TestListenableWorkerBuilder<DownloadWorker>(app).build().getForegroundInfo()
        }.notification.contentIntent
        assertNotNull("The notification of a download opens something", tap)
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
        }
        // The system may open an activity for a tap on a notification. A test that sends the same
        // intent has to ask for that.
        val options = if (android.os.Build.VERSION.SDK_INT >= 34) {
            android.app.ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(
                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                ).toBundle()
        } else {
            null
        }
        tap.send(app, 0, null, null, null, null, options)
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("download-queue").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun theTitleOfTheQueuePageSitsWhereTheTitleOfAPageOfSettingsSits() {
        openTheQueue()
        compose.onNodeWithTag("page-title").assertTextEquals("Download queue")
        val queue = compose.onNodeWithTag("page-title").fetchSemanticsNode().boundsInRoot
        goFromTheQueueToTheLicenses()
        val licenses = compose.onNodeWithTag("page-title").fetchSemanticsNode().boundsInRoot
        assertEquals("The two titles start at the same height", licenses.top, queue.top, 0.5f)
        assertEquals(
            "The two titles start at the same distance from the edge",
            licenses.left,
            queue.left,
            0.5f
        )
    }

    private fun goFromTheQueueToTheLicenses() {
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Licenses"))
        compose.onNode(hasText("Licenses") and hasClickAction()).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isEmpty()
        }
    }

    /**
     * The place of the back button and of the name of the app in the top bar of the page that
     * shows.
     */
    private fun topBar() =
        compose.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot to
            compose.onAllNodesWithText("OpenTune").onFirst().fetchSemanticsNode().boundsInRoot

    @Test fun theTopBarOfTheQueuePageSitsWhereTheTopBarOfAPageOfSettingsSits() {
        openTheQueue()
        val (queueBack, queueName) = topBar()
        goFromTheQueueToTheLicenses()
        val (back, name) = topBar()
        assertEquals(
            "The two back buttons start at the same distance from the edge",
            back.left,
            queueBack.left,
            0.5f
        )
        assertEquals("The two back buttons start at the same height", back.top, queueBack.top, 0.5f)
        assertEquals(
            "The name of the app starts at the same distance from the edge",
            name.left,
            queueName.left,
            0.5f
        )
        assertEquals("The name of the app starts at the same height", name.top, queueName.top, 0.5f)
    }

    @Test fun cancelAllStopsEveryWaitingDownloadAfterTheListenerAnswers() {
        app.downloads.list.add(
            listOf(
                Download(Track("2200002", "Second Song", "Queue Artist")),
                Download(Track("2200003", "Third Song", "Queue Artist"))
            )
        )
        openTheQueue()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Third Song").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Cancel all").assertIsEnabled().performClick()
        compose.waitUntilDisplayed(hasText("Cancel 3 downloads?"))
        compose.waitUntilDisplayed(hasText("Finished downloads stay on the device."))
        compose.onNodeWithText("Keep").performClick()
        compose.onAllNodesWithText("Cancel 3 downloads?").assertCountEquals(0)
        compose.onNodeWithText("Queued Song").assertIsDisplayed()
        compose.onNodeWithText("Cancel all").performClick()
        val confirm = hasText("Cancel all") and hasClickAction() and hasAnyAncestor(isDialog())
        compose.waitUntilDisplayed(confirm)
        compose.onNode(confirm).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun theCancelAllButtonStaysOnThePageAndIsDisabledWhenThereIsNothingToCancel() {
        openTheQueue()
        compose.onNodeWithText("Cancel all").assertIsEnabled()
        val bounds = compose.onNodeWithText("Cancel all").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("Cancel download").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Cancel all").assertIsNotEnabled()
        org.junit.Assert.assertEquals(
            "The button does not move",
            bounds,
            compose.onNodeWithText("Cancel all").fetchSemanticsNode().boundsInRoot
        )
    }

    @Test fun theQueueOpensFromOnDeviceAndACancelledDownloadLeavesIt() {
        openTheQueue()
        compose.onNodeWithText("Queued Song").assertIsDisplayed()
        compose.onNodeWithText("Queued \u00b7 Wi-Fi only").assertIsDisplayed()
        compose.onAllNodesWithText("Clear failed downloads").assertCountEquals(0)
        compose.onNodeWithContentDescription("Cancel download").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("device-list").assertIsDisplayed()
        compose.onAllNodesWithTag("download-card").assertCountEquals(0)
    }

    @Test fun aFailedDownloadCanBeTriedAgainAndClearedAndOnlyThenTheButtonShows() {
        // Nobody is signed in, so the download fails as soon as it may run.
        compose.runOnIdle { model.settings { it.copy(offline = false, downloadOnWifi = false) } }
        openTheQueue()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("Clear failed downloads").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.onNodeWithText("Clear failed downloads").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("Clear failed downloads").assertCountEquals(0)
    }

    /**
     * The rows of the page are read as they come near the screen, so the far end of a long queue
     * has to arrive as well.
     */
    @Test fun aLongQueueShowsEveryPartOfItself() {
        app.downloads.list.add(
            (1..2_000).map { Download(Track("22100$it", "Long $it", "Queue Artist")) }
        )
        openTheQueue()
        compose.waitUntil(10_000) { model.state.value.downloads.waiting == 2_001 }
        assertTrue(
            "The screen holds only the first rows: ${model.state.value.downloads.head.size}",
            model.state.value.downloads.head.size <=
                io.github.yyan115.opentune.ui.DownloadQueueState.HEAD
        )
        for (index in listOf(0, 700, 2_000, 1_300)) {
            compose.onNodeWithTag("download-queue").performScrollToIndex(index)
            val title = if (index == 0) "Queued Song" else "Long $index"
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
            }
        }
        // The row that was scrolled to belongs to its song: its button cancels that song and no
        // other.
        val row = compose.onNodeWithText("Long 1300").fetchSemanticsNode().boundsInRoot
        val buttons = compose.onAllNodesWithContentDescription("Cancel download")
        buttons[
            buttons.fetchSemanticsNodes().indexOfFirst {
                row.center.y in
                    it.boundsInRoot.top..it.boundsInRoot.bottom
            }
        ].performClick()
        compose.waitUntil(10_000) { !app.downloads.list.waits("221001300") }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Long 1300").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("Long 1301").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2_000, app.downloads.list.waiting())
    }
}
