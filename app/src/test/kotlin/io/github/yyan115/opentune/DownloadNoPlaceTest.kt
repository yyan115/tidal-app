package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.Downloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The downloads wait while their folder is away or their storage is full. No song fails for it, a
 * song that has no place is not fetched, and what arrived before is not fetched again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadNoPlaceTest {
    private val manager
        get() = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
    private val more = (1..3).map { Track("293000$it", "Place $it", "Place Artist") }

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    /** How TIDAL sends the songs, and the folder that they go to. */
    private fun each(test: (DownloadStage, String) -> Unit) {
        for (segments in listOf(true, false)) {
            for (picked in listOf(true, false)) {
                val name = "${if (segments) "segments" else "one file"}, picked folder: $picked"
                DownloadStage(segments, picked, renames = true).use { test(it, name) }
            }
        }
    }

    private fun DownloadStage.reasons() =
        app.downloads.list.rows(0, 100).filter { !it.failed }.mapNotNull { it.error }

    private fun DownloadStage.failed() = app.downloads.list.failed()

    // Fixes: Songs fetched from TIDAL and thrown away while the download folder is missing
    // Fixes the kind (table): Songs fetched from TIDAL and thrown away while the download folder is missing
    @Test fun noSongIsFetchedWhileTheFolderIsAway() = each { stage, name ->
        stage.queue()
        val _ = stage.app.downloads.list.add(more.map { Download(it) })
        stage.storage.away = true
        repeat(3) {
            stage.run()
            assertEquals("Bytes that TIDAL sent: $name", 0, stage.sent)
            assertEquals("Songs that failed: $name", 0, stage.failed())
            assertEquals(name, 1 + more.size, stage.app.downloads.list.waiting())
            assertEquals("The reason shows once: $name", listOf("folder"), stage.reasons())
            assertEquals(name, ListenableWorker.Result.retry(), stage.result)
        }
        stage.storage.away = false
        stage.run()
        assertEquals(name, 0, stage.app.downloads.list.waiting())
        assertEquals("Each song is sent once: $name", (1 + more.size) * stage.size, stage.sent)
        assertEquals(name, emptyList<String>(), stage.wrong())
    }

    /**
     * Lets [happen] change the storage at each place of a download, runs the job until [over], and
     * checks that the song was sent once and arrived.
     */
    private fun atEachPlace(
        reasons: Set<String>,
        happen: (DownloadStage) -> Unit,
        over: (DownloadStage) -> Unit
    ) = each { stage, route ->
        stage.queue()
        stage.run()
        val places = stage.places.toList()
        val lastRequest = places.indexOfLast { it.startsWith("a request") }
        for (number in places.indices) {
            val name = "$route, ${places[number]} ($number)"
            stage.clear()
            stage.queue()
            stage.run { if (it == number) happen(stage) }
            assertEquals("Songs that failed: $name", 0, stage.failed())
            assertTrue("$name: the song is lost", stage.saved || stage.waits)
            assertTrue("$name: ${stage.reasons()}", reasons.containsAll(stage.reasons()))
            over(stage)
            stage.cleanUp()
            stage.run()
            assertTrue("$name: ${stage.log()}", stage.saved)
            assertEquals(name, emptyList<String>(), stage.wrong())
            // A request that ran when the storage went away can be made again.
            if (number > lastRequest) assertEquals("Bytes sent: $name", stage.size, stage.sent)
        }
    }

    // Fixes: Songs fetched from TIDAL and thrown away while the download folder is missing
    @Test fun aFolderThatGoesAwayAtAnyPlaceTakesNoSong() = atEachPlace(
        setOf("folder", "interrupted"),
        { it.storage.away = true },
        { it.storage.away = false }
    )

    // Fixes: Waiting downloads standing still after the storage was full
    @Test fun aStorageThatIsFullFromAnyPlaceOnTakesNoSong() = atEachPlace(
        setOf("save"),
        { it.storage.full = true },
        { it.storage.full = false }
    )

    @Test fun anotherFolderThatTheListenerPicksEndsTheWaitAtOnce() = each { stage, name ->
        stage.app.downloads.start()
        assertTrue("The app follows the settings", AppThreads.awaitFree(30_000))
        stage.app.downloads.add(listOf(stage.song))
        val waiting = job().id
        stage.storage.away = true
        stage.run()
        assertEquals(name, listOf("folder"), stage.reasons())
        assertEquals("$name: the same job comes back later", waiting, job().id)
        stage.app.settings.update { it.copy(downloadFolder = "${stage.storage.tree}-2") }
        assertTrue(AppThreads.awaitFree(30_000))
        assertNotEquals("$name: a job for the other folder", waiting, job().id)
        assertEquals("$name: it begins at once", 0L, job().initialDelayMillis)
        manager.cancelUniqueWork(Downloads.WORK).result.get()
    }

    /** A song that arrived starts the count of the waits anew, and the next job needs room too. */
    @Test fun aJobThatWaitedForRoomIsFollowedByAnotherOneAfterASongAlone() = each { stage, name ->
        val list = stage.app.downloads.list
        val _ = list.add((listOf(stage.song) + more).map { Download(it) })
        stage.storage.full = true
        stage.run()
        val first = job().id
        stage.forRoom = true
        stage.run()
        assertEquals("$name: nothing arrived, so the wait grows", first, job().id)
        stage.storage.full = false
        stage.run { if (list.waiting() <= more.size) stage.storage.full = true }
        assertEquals("$name: one song arrived", more.size, list.waiting())
        assertNotEquals(name, first, job().id)
        assertTrue(name, job().constraints.requiresStorageNotLow())
        manager.cancelUniqueWork(Downloads.WORK).result.get()
    }

    private fun job(): WorkInfo = manager.getWorkInfosForUniqueWork(Downloads.WORK).get()
        .single { !it.state.isFinished }

    // Fixes: Waiting downloads standing still after the storage was full
    // Fixes the kind (table): Waiting downloads standing still after the storage was full
    @Test fun aFullStorageLeavesAJobThatWaitsForRoomHoweverOftenTheAppStarts() = each {
            stage,
            name
        ->
        stage.queue()
        val _ = stage.app.downloads.list.add(more.map { Download(it) })
        stage.storage.full = true
        stage.run()
        val afterTheRun = job()
        assertTrue("$name: waits for room", afterTheRun.constraints.requiresStorageNotLow())
        assertTrue("$name: does not run at once", afterTheRun.initialDelayMillis > 0)
        repeat(3) {
            // A start of the process leaves the job that waits for room alone.
            stage.app.downloads.start()
            assertTrue(AppThreads.awaitFree(30_000))
            assertEquals("$name: a start", afterTheRun.id, job().id)
            // The full storage takes no song, whenever the job runs.
            stage.forRoom = true
            stage.run()
            assertEquals("Songs that failed: $name", 0, stage.failed())
            assertEquals(name, 1 + more.size, stage.app.downloads.list.waiting())
            assertEquals(name, listOf("save"), stage.reasons())
        }
        assertEquals("Only the first song was sent: $name", stage.size, stage.sent)
        stage.storage.full = false
        stage.run()
        assertEquals(name, 0, stage.app.downloads.list.waiting() + stage.failed())
        manager.cancelUniqueWork(Downloads.WORK).result.get()
    }
}
