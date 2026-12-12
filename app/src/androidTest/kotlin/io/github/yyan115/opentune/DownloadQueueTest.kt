package io.github.yyan115.opentune

import org.junit.Assert.assertNotNull
import kotlinx.coroutines.runBlocking
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadRequests
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The download queue has its own page, a download follows the switch for mobile data, and a failed download can be cleared. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadQueueTest {
    @get:Rule(order = -2) val cleanup = LibraryCleanup()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val manager get() = WorkManager.getInstance(app)
    private val track = Track("2200001", "Queued Song", "Queue Artist")
    private val name = "download:${track.id}"

    private fun request(constraints: Constraints = Constraints.NONE, song: Track = track) = OneTimeWorkRequestBuilder<DownloadWorker>()
        .setInputData(workDataOf("track" to JsonCodec.encodeTrack(song).toString())).setConstraints(constraints)
        .addTag("audio-download").addTag("track:${song.id}").build()

    /** The download waits for a device that is idle, which a device in a test is not. */
    private fun queueWaiting() {
        manager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request(Constraints.Builder().setRequiresDeviceIdle(true).build())).result.get()
    }

    @Before fun queueADownloadThatWaits() {
        app.library.save(track)
        queueWaiting()
        val first = manager.getWorkInfosForUniqueWork(name).get().single().id
        // A change of the switch for mobile data makes the app queue the waiting downloads again, in the background and without the wait for an
        // idle device. When the switch changes here, the test goes on once that has happened, and then queues its download again.
        val changes = compose.runOnIdle { !model.state.value.settings.downloadOnWifi }
        compose.runOnIdle { model.settings { it.copy(theme = "dark", welcomeDone = true, offline = false, downloadOnWifi = true) } }
        if (changes) {
            compose.waitUntil(15_000) { manager.getWorkInfosForUniqueWork(name).get().let { list -> list.isNotEmpty() && list.none { it.id == first } } }
            queueWaiting()
        }
    }

    @After fun clean() {
        manager.cancelAllWorkByTag("audio-download").result.get()
        manager.pruneWork().result.get()
        app.library.removeLocal(track.id)
    }

    private fun openTheQueue() {
        // The queue opens from the card of the downloads, the one entry to it in the list of what is on the device.
        val entry = hasTestTag("download-card")
        compose.waitUntil(10_000) { compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("device-list").performScrollToNode(entry)
        compose.onAllNodes(entry).onFirst().performClick()
        // The page slides in, and on a slow device the first frames after the tap show it outside the screen.
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("download-queue").assertIsDisplayed() }.isSuccess }
    }

    @Test fun aTapOnTheNotificationOfADownloadOpensTheQueueFromAnotherPage() {
        val tap = runBlocking { TestListenableWorkerBuilder<DownloadWorker>(app).build().getForegroundInfo() }.notification.contentIntent
        assertNotNull("The notification of a download opens something", tap)
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty() }
        // The system may open an activity for a tap on a notification. A test that sends the same intent has to ask for that.
        val options = if (android.os.Build.VERSION.SDK_INT >= 34) android.app.ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
        tap.send(app, 0, null, null, null, null, options)
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("download-queue").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun theTitleOfTheQueuePageSitsWhereTheTitleOfAPageOfSettingsSits() {
        openTheQueue()
        compose.onNodeWithTag("page-title").assertTextEquals("Download queue")
        val queue = compose.onNodeWithTag("page-title").fetchSemanticsNode().boundsInRoot
        goFromTheQueueToTheLicenses()
        val licenses = compose.onNodeWithTag("page-title").fetchSemanticsNode().boundsInRoot
        assertEquals("The two titles start at the same height", licenses.top, queue.top, 0.5f)
        assertEquals("The two titles start at the same distance from the edge", licenses.left, queue.left, 0.5f)
    }

    private fun goFromTheQueueToTheLicenses() {
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Licenses"))
        compose.onNode(hasText("Licenses") and hasClickAction()).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isEmpty() }
    }

    /** The place of the back button and of the name of the app in the top bar of the page that shows. */
    private fun topBar() = compose.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot to compose.onAllNodesWithText("OpenTune").onFirst().fetchSemanticsNode().boundsInRoot

    @Test fun theTopBarOfTheQueuePageSitsWhereTheTopBarOfAPageOfSettingsSits() {
        openTheQueue()
        val (queueBack, queueName) = topBar()
        goFromTheQueueToTheLicenses()
        val (back, name) = topBar()
        assertEquals("The two back buttons start at the same distance from the edge", back.left, queueBack.left, 0.5f)
        assertEquals("The two back buttons start at the same height", back.top, queueBack.top, 0.5f)
        assertEquals("The name of the app starts at the same distance from the edge", name.left, queueName.left, 0.5f)
        assertEquals("The name of the app starts at the same height", name.top, queueName.top, 0.5f)
    }

    @Test fun cancelAllStopsEveryWaitingDownloadAfterTheListenerAnswers() {
        val waiting = Constraints.Builder().setRequiresDeviceIdle(true).build()
        listOf(Track("2200002", "Second Song", "Queue Artist"), Track("2200003", "Third Song", "Queue Artist")).forEach { song ->
            app.library.save(song)
            manager.enqueueUniqueWork("download:${song.id}", ExistingWorkPolicy.REPLACE, request(waiting, song)).result.get()
        }
        try {
            openTheQueue()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Third Song").fetchSemanticsNodes().isNotEmpty() }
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
            compose.waitUntil(10_000) { compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            listOf("2200002", "2200003").forEach { app.library.removeLocal(it) }
        }
    }

    @Test fun theCancelAllButtonStaysOnThePageAndIsDisabledWhenThereIsNothingToCancel() {
        openTheQueue()
        compose.onNodeWithText("Cancel all").assertIsEnabled()
        val bounds = compose.onNodeWithText("Cancel all").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("Cancel download").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Cancel all").assertIsNotEnabled()
        org.junit.Assert.assertEquals("The button does not move", bounds, compose.onNodeWithText("Cancel all").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun theQueueOpensFromOnDeviceAndACancelledDownloadLeavesIt() {
        openTheQueue()
        compose.onNodeWithText("Queued Song").assertIsDisplayed()
        compose.onNodeWithText("Queued \u00b7 Wi-Fi only").assertIsDisplayed()
        compose.onAllNodesWithText("Clear failed downloads").assertCountEquals(0)
        compose.onNodeWithContentDescription("Cancel download").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("device-list").assertIsDisplayed()
        compose.onAllNodesWithTag("download-card").assertCountEquals(0)
    }

    @Test fun aFailedDownloadCanBeTriedAgainAndClearedAndOnlyThenTheButtonShows() {
        // Nobody is signed in, so this download fails.
        manager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request()).result.get()
        openTheQueue()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Clear failed downloads").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.onNodeWithText("Clear failed downloads").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("The queue is empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Clear failed downloads").assertCountEquals(0)
    }

    @Test fun turningOnMobileDataQueuesAWaitingDownloadAgainWithTheNewRule() {
        val before = manager.getWorkInfosForUniqueWork(name).get().single { it.state == WorkInfo.State.ENQUEUED }.id
        compose.runOnIdle { model.settings { it.copy(downloadOnWifi = false) } }
        compose.waitUntil(15_000) { manager.getWorkInfosForUniqueWork(name).get().let { list -> list.isNotEmpty() && list.none { it.id == before } } }
        assertTrue("The waiting download was queued again", manager.getWorkInfosForUniqueWork(name).get().none { it.id == before })
    }

    @Test fun applyingTheSameRuleTwiceKeepsOneWaitingDownload() {
        // Applying the rule again queues the waiting download again and never adds a second one.
        DownloadRequests.applyNetworkRule(app, wifiOnly = false)
        DownloadRequests.applyNetworkRule(app, wifiOnly = false)
        compose.waitUntil(15_000) { manager.getWorkInfosForUniqueWork(name).get().isNotEmpty() }
        assertTrue(manager.getWorkInfosForUniqueWork(name).get().size <= 1)
    }
}
