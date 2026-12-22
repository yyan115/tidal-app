package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.UnsavedFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What the next start of the app does with the downloads that a stop left: a song that waits has a
 * job, and a file without its song goes.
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
}
