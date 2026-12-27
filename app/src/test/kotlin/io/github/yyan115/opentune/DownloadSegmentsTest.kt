package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A song whose segments arrive and make no file has a fault of its own. Segments that an earlier
 * try kept are fetched once more, because the fault can lie in them, and then the song has failed.
 * A storage that takes no file is no fault of the song.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadSegmentsTest {
    private val more = (1..2).map { Track("295000$it", "Segments $it", "Segments Artist") }

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    private fun stage(test: (DownloadStage) -> Unit) {
        for (picked in listOf(true, false)) {
            DownloadStage(segments = true, picked, renames = true).use(test)
        }
    }

    private fun DownloadStage.streams() = places.count {
        it == "a request for playbackinfopostpaywall"
    }

    @Test fun segmentsThatNeverMakeAFileFailTheSongAndNoOther() = stage { stage ->
        for (others in listOf(emptyList(), more)) {
            stage.clear()
            stage.queue()
            val _ = stage.app.downloads.list.add(others.map { Download(it) })
            stage.codec = { if (it == stage.song.id) "flac" else "mp4a.40.2" }
            stage.run()
            val name = "${others.size} songs behind it"
            assertEquals(
                name,
                listOf(Download(stage.song, failed = true, error = "problem:STREAM_INVALID:0")),
                stage.app.downloads.list.rows(0, 10)
            )
            assertTrue(name, others.all { stage.app.library.get(it.id)?.onDevice == true })
            assertEquals("Sent once: $name", (1 + others.size) * stage.size, stage.sent)
            assertEquals("Nothing is kept: $name", emptyList<String>(), stage.wrong())
            assertEquals(name, ListenableWorker.Result.success(), stage.result)
            // The listener tries it again when TIDAL has repaired the song.
            stage.codec = { "mp4a.40.2" }
            stage.queue()
            stage.run()
            assertTrue("Tried again: ${stage.log()}", stage.saved)
        }
    }

    @Test fun keptSegmentsThatMakeNoFileAreFetchedOnceMore() = stage { stage ->
        for (repaired in listOf(true, false)) {
            val name = "TIDAL repaired the song: $repaired"
            stage.clear()
            stage.queue()
            stage.codec = { "flac" }
            // Android stops the first run when the segments are there, and they are kept.
            stage.run { if (stage.sent == stage.size) stage.stopByAndroid() }
            assertTrue("The song waits: ${stage.log()}", stage.waits)
            if (repaired) stage.codec = { "mp4a.40.2" }
            stage.run()
            assertEquals("$name: ${stage.log()}", repaired, stage.saved)
            assertEquals(name, if (repaired) 0 else 1, stage.app.downloads.list.failed())
            assertEquals("The stream was asked for once more: $name", 1, stage.streams())
            assertEquals("The segments were sent twice: $name", 2 * stage.size, stage.sent)
            assertEquals(name, emptyList<String>(), stage.wrong())
        }
    }

    @Test fun aStorageThatFailsTakesNoSongHoweverTheSongsArrive() {
        val songs = (1..6).map { Track("295100$it", "Written $it", "Segments Artist") }
        for (segments in listOf(true, false)) {
            DownloadStage(segments, picked = true, renames = true).use { stage ->
                // A memory card that fails, and a folder on a server whose connection breaks.
                for (code in listOf("EIO (I/O error)", "EPIPE (Broken pipe)")) {
                    val name = "$code, segments: $segments"
                    stage.clear()
                    val _ = stage.app.downloads.list.add(songs.map { Download(it) })
                    stage.app.downloadFiles.writeFailure = { IOException("write failed: $code") }
                    repeat(3) { stage.run() }
                    assertEquals("Songs that failed: $name", 0, stage.app.downloads.list.failed())
                    assertEquals(name, songs.size, stage.app.downloads.list.waiting())
                    stage.app.downloadFiles.writeFailure = null
                    stage.run()
                    val arrived = songs.count { stage.app.library.get(it.id)?.onDevice == true }
                    assertEquals("After the storage is well: $name", songs.size, arrived)
                    assertEquals("Sent once: $name", songs.size * stage.size, stage.sent)
                }
            }
        }
    }
}
