package io.github.yyan115.opentune

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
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
 * A storage without room takes no song from the queue. The run stops with the song that met it, no
 * request goes to TIDAL for the songs behind it, and all of them arrive when Android has room
 * again. The storage fails every write with "no space left on device". The downloads run in the
 * real WorkManager against a fake TIDAL.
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
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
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
        shell("cmd devicestoragemonitor reset -f")
        songs.forEach { song ->
            app.library.get(song.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
        }
        app.downloadFiles.writeFailure = null
    }

    private fun shell(command: String) =
        instrumentation.uiAutomation.executeShellCommand(command).use {
            val _ = ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }

    private fun until(what: String, seconds: Int = 60, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError(
                    "After $seconds s: $what. ${list.rows(0, 9).map { it.error to it.failed }}, " +
                        "${app.downloads.transfer.value} runs, jobs ${jobs()}"
                )
            }
            Thread.sleep(20)
        }
    }

    private fun jobs() = manager.getWorkInfosForUniqueWork(Downloads.WORK).get()
        .filter { !it.state.isFinished }

    private fun saved(song: Track) = app.library.get(song.id)?.onDevice == true

    /** The requests for the address of a stream. */
    private fun streams() = tidal.log.count { it.contains("playbackinfopostpaywall") }

    private fun fillTheStorage() {
        app.downloads.add(songs)
        until("the queue stands still, and its job waits for room") {
            list.held() && jobs().singleOrNull()?.constraints?.requiresStorageNotLow() == true
        }
    }

    // Fixes: Every waiting download failing when the storage is full
    // Fixes: Waiting downloads standing still after the storage was full
    @Test fun everySongWaitsWhileTheStorageIsFullAndArrivesWhenAndroidHasRoomAgain() {
        // Android calls its storage low, so the job that waits for room does not start.
        shell("cmd devicestoragemonitor force-low -f")
        fillTheStorage()
        assertEquals(
            "Every song waits, and the first one says why",
            songs.map { Download(it, error = if (it == songs[0]) "save" else null) },
            list.rows(0, 10)
        )
        assertEquals(
            "The audio could not be saved. Check available storage and retry.",
            app.downloadErrorText("save")
        )
        assertEquals("Only the first song asked TIDAL for its address", 1, streams())
        assertTrue("No song is saved", songs.none(::saved))
        app.downloadFiles.writeFailure = null
        shell("cmd devicestoragemonitor reset -f")
        until("every song is saved", seconds = 120) { songs.all(::saved) && list.waiting() == 0 }
        assertEquals("No song failed", 0, list.failed())
        assertEquals("Each song asked for its address once", songs.size, streams())
    }

    @Test fun theQueueGoesOnAtOnceWhenTheListenerAsksForTheSongsAgain() {
        shell("cmd devicestoragemonitor force-low -f")
        fillTheStorage()
        app.downloadFiles.writeFailure = null
        app.downloads.add(songs)
        until("every song is saved") { songs.all(::saved) && list.waiting() == 0 }
        assertEquals("No song failed", 0, list.failed())
    }
}
