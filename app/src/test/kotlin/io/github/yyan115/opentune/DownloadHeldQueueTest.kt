package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.Downloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The waits of a queue that stands still. They grow while nothing arrives, they begin anew after a
 * song has arrived and when the listener opens the app, and a start of the process, which Android
 * makes for the job as well, leaves them alone.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadHeldQueueTest {
    private val manager
        get() = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
    private val songs = (1..4).map { Track("296000$it", "Wait $it", "Wait Artist") }

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    private fun stage(test: (DownloadStage) -> Unit) {
        DownloadStage(segments = true, picked = false, renames = true).use {
            manager.cancelUniqueWork(Downloads.WORK).result.get()
            val _ = it.app.downloads.list.add(songs.map(::Download))
            test(it)
        }
        manager.cancelUniqueWork(Downloads.WORK).result.get()
    }

    private fun job(): WorkInfo? = manager.getWorkInfosForUniqueWork(Downloads.WORK).get()
        .singleOrNull { !it.state.isFinished }

    private fun DownloadStage.outage() {
        trouble = { if (it.url.host == "api.example.test") 503 to "{}" else null }
    }

    @Test fun theWaitBeginsAnewAfterASongHasArrivedAndNotBefore() = stage { stage ->
        // The outage begins with the second song.
        stage.run {
            if (stage.app.downloads.transfer.value?.trackId == songs[1].id) stage.outage()
        }
        assertEquals("One song arrived", songs.size - 1, stage.app.downloads.list.waiting())
        assertEquals(ListenableWorker.Result.retry(), stage.result)
        val first = checkNotNull(job()) { "The count of the starts goes on after a song" }
        assertEquals(0, first.runAttemptCount)
        assertEquals(DownloadRetry.WAIT_SECONDS * 1_000, first.initialDelayMillis)
        repeat(2) {
            stage.run()
            assertEquals(ListenableWorker.Result.retry(), stage.result)
            assertEquals("Nothing arrived, so the wait grows", first.id, job()?.id)
        }
    }

    @Test fun aStartOfTheProcessKeepsTheWaitAndAnOpenedAppEndsIt() = stage { stage ->
        stage.app.downloads.add(listOf(songs[0].copy(id = "2960009")))
        val waiting = checkNotNull(job())
        stage.outage()
        stage.run()
        assertTrue("The queue stands still", stage.app.downloads.list.held())
        repeat(3) {
            stage.app.downloads.start()
            assertTrue("The start ends", AppThreads.awaitFree(30_000))
            assertEquals("A start of the process", waiting.id, job()?.id)
        }
        stage.app.downloads.tryAgain()
        assertTrue(AppThreads.awaitFree(30_000))
        assertNotEquals("The listener opens the app", waiting.id, job()?.id)
        assertEquals("The job begins at once", 0L, job()?.initialDelayMillis)
        // A queue that goes on has a job that needs no help.
        stage.trouble = { null }
        val next = job()?.id
        stage.run {
            if (!stage.app.downloads.list.held()) stage.app.downloads.tryAgain()
        }
        assertTrue(AppThreads.awaitFree(30_000))
        assertEquals(next, job()?.id)
    }

    @Test fun aServerThatAsksForAWaitIsAskedForNoOtherSongBeforeItIsOver() = stage { stage ->
        stage.outage()
        stage.run()
        stage.retryAfter = 100
        // The run waits half a second in the place of the hundred that the server asks for.
        stage.app.downloads.waitScale = 0.005
        val asked = mutableListOf<Long>()
        stage.run {
            if (stage.places[it] == "a request for playbackinfopostpaywall") {
                asked += System.nanoTime()
            }
        }
        assertEquals("Songs that were asked", 3, asked.size)
        val waits = asked.zipWithNext { one, next -> (next - one) / 1_000_000 }
        assertTrue("$waits", waits.all { it >= 500 })
    }

    /** The app was ended in the middle of a run, before the queue had a reason to show. */
    @Test fun aRunThatFindsNotesWithoutAReasonOnlyLooksWhetherTheTroubleIsOver() = stage { stage ->
        stage.outage()
        stage.app.downloads.list.noteAsked(songs[0].id)
        assertEquals("No reason", false, stage.app.downloads.list.held())
        stage.run()
        val asked = stage.places.count { it == "a request for playbackinfopostpaywall" }
        assertEquals("One try for each of three songs", 3, asked)
        assertTrue("The reason shows", stage.app.downloads.list.held())
    }

    @Test fun aSongThatArrivesTakesTheNotesOfTheRunAway() = stage { stage ->
        // The first two songs do not arrive, and the last one does. The queue was not held before.
        stage.trouble = {
            val refused = songOf(it) in songs.take(2).map { song -> song.id }
            if (refused && it.url.host == "api.example.test") 503 to "{}" else null
        }
        val left = mutableSetOf<Int>()
        stage.run {
            val arrived = stage.app.library.get(songs[3].id)?.onDevice == true
            val next = stage.app.downloads.transfer.value?.trackId == songs[1].id
            if (arrived && next) left += stage.app.downloads.list.asked()
        }
        assertEquals("Notes at the next song", setOf(0), left)
    }

    @Test fun anOpenedAppAlsoTriesAQueueThatWaitsForRoom() = stage { stage ->
        stage.storage.full = true
        stage.run()
        assertEquals(true, job()?.constraints?.requiresStorageNotLow())
        stage.app.downloads.tryAgain()
        assertTrue(AppThreads.awaitFree(30_000))
        assertEquals(false, job()?.constraints?.requiresStorageNotLow())
        assertEquals("The job begins at once", 0L, job()?.initialDelayMillis)
    }
}
