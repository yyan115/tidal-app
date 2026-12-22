package io.github.yyan115.opentune

import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.UnsavedFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What the next start of the app does with the downloads that a stop left: a song that waits has a
 * job, a file without its song goes, and an old download has one copy. A song that waits has a job
 * as well when only a part of its list could be added.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadNextStartTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val manager get() = WorkManager.getInstance(app)

    // The jobs of this WorkManager wait for a network that never comes, so none of them runs.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    private fun jobs() = manager.getWorkInfosForUniqueWork(Downloads.WORK).get().count {
        !it.state.isFinished
    }

    private fun untilOneJobWaits() {
        val end = System.currentTimeMillis() + 10_000
        while (jobs() == 0 && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals("One job works through the queue", 1, jobs())
    }

    /** What the device holds at each place of [run], as if the app were stopped there. */
    private fun photos(stage: DownloadStage, run: ((Int) -> Unit) -> Unit): Map<String, File> {
        val photos = mutableListOf<File>()
        run { photos += stage.photograph("next-$it") }
        return photos.withIndex().associate {
            "${stage.places[it.index]} (${it.index})" to it.value
        }
    }

    @Test fun theNextStartRemovesTheFileAndGivesTheSongThatWaitsAJob() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            stage.queue()
            val photo = photos(stage, stage::run).entries.first {
                it.key.startsWith("after the last write")
            }
            stage.startFrom(photo.value)
            assertEquals("The file is there after the stop", 1, stage.storage.files().size)
            assertEquals("No job of an earlier test is left", 0, jobs())
            stage.app.downloads.start()
            untilOneJobWaits()
            assertEquals(emptyList<String>(), stage.wrong())
            assertTrue(stage.waits)
        }

    @Test fun aFileThatIsNotedAndStillOnRecordAsCutIsRemoved() =
        DownloadStage(segments = true, picked = true, renames = true).use { stage ->
            stage.queue()
            // The app is stopped after the file got the name of the song and was noted, and before
            // it left the record of the cut files.
            val photo = photos(stage, stage::run).entries.first {
                it.key.startsWith("after the name of the song")
            }
            stage.startFrom(photo.value)
            val file = stage.storage.files().single()
            UnsavedFiles(stage.app).add(UnsavedFiles.Entry(stage.song.id, file.uri))
            stage.cleanUp()
            assertEquals(emptyList<String>(), stage.wrong())
        }

    // Fixes: Old copy of a download left after the app was stopped while moving it
    // Fixes the kind (table): Old copy of a download left after the app was stopped while moving it
    @Test fun anEndOfTheAppWhileAnOldDownloadMovesLeavesOneCopyOfTheSong() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            stage.makeOld()
            assertEquals(emptyList<String>(), stage.wrong())
            val photos = photos(stage, stage::move)
            assertTrue("The download did not move: ${stage.log()}", stage.saved && !stage.old)
            assertEquals("After a move that nothing stopped", emptyList<String>(), stage.wrong())
            val wrong = photos.flatMap { (place, photo) ->
                stage.startFrom(photo)
                stage.cleanUp()
                val first = stage.wrong() + if (stage.saved) emptyList() else listOf("no song")
                if (stage.old) stage.move()
                val then = stage.wrong() + if (stage.old) listOf("not moved") else emptyList()
                (first + then).map { "$place: $it" }
            }
            assertEquals("", wrong.joinToString("\n"))
        }

    // Fixes: Part of a long list waiting without end in the download queue
    // Fixes the kind (table): Part of a long list waiting without end in the download queue
    @Test fun theSongsThatWereAddedBeforeAnErrorHaveAJobWhicheverPartFails() {
        for (added in listOf(500, 1_000)) {
            app.library.writableDatabase.execSQL(
                "CREATE TRIGGER full BEFORE INSERT ON download_queue " +
                    "WHEN (SELECT COUNT(*) FROM download_queue) >= $added " +
                    "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
            )
            assertThrows(SQLiteException::class.java) {
                app.downloads.add((1..1_100).map { Track("26$it", "Song $it", "List Artist") })
            }
            assertEquals("The part before the error waits", added, app.downloads.list.waiting())
            untilOneJobWaits()
            app.library.writableDatabase.execSQL("DROP TRIGGER full")
            app.downloads.cancelAll()
            manager.cancelUniqueWork(Downloads.WORK).result.get()
        }
    }
}
