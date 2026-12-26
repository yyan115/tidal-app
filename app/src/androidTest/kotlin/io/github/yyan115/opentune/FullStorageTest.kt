package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Downloads
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A storage without room fails the song that met it, once, and stops the run. The songs behind it
 * keep waiting, and no request goes to TIDAL for them. The storage fails every write with "no space
 * left on device". The downloads run in the real
 * WorkManager against a fake TIDAL.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FullStorageTest {
    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val manager get() = WorkManager.getInstance(app)
    private val list get() = app.downloads.list
    private val songs = (1..4).map { Track("240010$it", "Full $it", "Queue Artist") }

    @Before fun serveTheStreamAndFillTheStorage() {
        app.settings.update { it.copy(offline = false, downloadOnWifi = false) }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio += mapOf(
            "init.mp4" to segments.initialization,
            "seg1.m4s" to segments.first,
            "seg2.m4s" to segments.second
        )
        app.downloadFiles.writeFailure = {
            IOException("write failed: ENOSPC (No space left on device)")
        }
    }

    @After fun removeTheFiles() {
        songs.forEach { song ->
            app.library.get(song.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
        }
        app.downloadFiles.writeFailure = null
    }

    private fun until(what: String, seconds: Int = 60, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError(
                    "After $seconds s: $what. ${list.waiting()} wait, ${list.failed()} failed, " +
                        "${app.downloads.transfer.value} runs"
                )
            }
            Thread.sleep(20)
        }
    }

    private fun saved(song: Track) = app.library.get(song.id)?.onDevice == true

    private fun jobsEnded() = manager.getWorkInfosForUniqueWork(Downloads.WORK).get()
        .all { it.state.isFinished }

    /** The requests for the address of a stream. */
    private fun streams() = tidal.log.count { it.contains("playbackinfopostpaywall") }

    // Fixes: Every waiting download failing when the storage is full
    @Test fun theSongThatMetTheFullStorageFailsOnceAndTheSongsBehindItKeepWaiting() {
        app.downloads.add(songs)
        until("the first song failed and the job ended") { list.failed() == 1 && jobsEnded() }
        val failed = list.rows(0, 10).filter { it.failed }
        assertEquals("One song failed", listOf(songs[0].id), failed.map { it.track.id })
        assertEquals(
            "The reason is the one that the app shows for a song that cannot be saved",
            "save",
            failed.single().error
        )
        assertEquals(
            "The audio could not be saved. Check available storage and retry.",
            app.downloadErrorText(failed.single().error)
        )
        assertEquals("The other songs keep waiting", songs.size - 1, list.waiting())
        assertEquals("Only the first song asked TIDAL for its address", 1, streams())
        assertTrue("No song is saved", songs.none(::saved))
    }

    @Test fun theQueueGoesOnWhenThereIsRoomAgainAndTheSongIsTriedAgain() {
        app.downloads.add(songs)
        until("the first song failed and the job ended") { list.failed() == 1 && jobsEnded() }
        app.downloadFiles.writeFailure = null
        app.downloads.add(listOf(songs[0]))
        until("every song is saved") { songs.all(::saved) && list.waiting() == 0 }
        assertEquals("No song failed", 0, list.failed())
    }
}
