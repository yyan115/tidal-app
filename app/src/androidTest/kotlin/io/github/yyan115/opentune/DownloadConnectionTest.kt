package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.TestListenableWorkerBuilder
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.data.PartialDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A download whose connection breaks off runs again, and counts as failed only when it broke off at
 * every try. The service is a fake one on the device.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadConnectionTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val tidal = FakeTidal()

    @get:Rule(order = 1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val track = Track("2200301", "Broken Walk", "Connection Artist")
    private lateinit var segments: FlacSegments

    @Before fun serveTheStream() {
        queue.changeSettings { it.copy(offline = false, downloadOnWifi = false) }
        // The waits between the tries are left out, unless a test looks at one.
        app.downloads.waitScale = 0.0
        segments = FlacSegments()
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio["init.mp4"] = segments.initialization
        tidal.audio["seg1.m4s"] = segments.first
        tidal.audio["seg2.m4s"] = segments.second
        val _ = app.downloads.list.add(listOf(Download(track)))
    }

    @After fun clean() {
        app.library.get(track.id)?.localUri?.let {
            val _ = runCatching { app.downloadFiles.delete(Uri.parse(it)) }
        }
        app.library.removeLocal(track.id)
        DownloadRetry.forget(track.id)
        // What a broken try kept is removed, so the next test starts without it.
        PartialDownload(app, track.id).drop()
    }

    /** One run of the job, which works until nothing waits. */
    private suspend fun run() {
        TestListenableWorkerBuilder<DownloadWorker>(app).build().doWork()
    }

    private val saved get() = app.library.get(track.id)?.onDevice == true
    private val failure get() = app.downloads.list.rows(0, 1).singleOrNull()?.error
    private fun asked() = tidal.log.count { it.contains("playbackinfopostpaywall") }

    /** The lines of the debug log about downloads and errors since [from]. */
    private fun logged(from: Long) = app.debugLog.entries().filter {
        it.at >= from && it.category in setOf(DebugLog.Category.DL, DebugLog.Category.ERROR)
    }.map { it.text }

    @Test fun aDownloadWhoseConnectionBrokeOffRunsAgainAndSucceeds() {
        val from = System.currentTimeMillis()
        tidal.breaks["seg2.m4s"] = 1
        runBlocking { run() }
        assertTrue("${logged(from)}", saved)
        val file = app.contentResolver.openInputStream(
            Uri.parse(app.library.get(track.id)!!.localUri)
        )!!.use { it.readBytes() }
        assertArrayEquals(
            "The file holds the whole audio",
            segments.frames,
            file.copyOfRange(file.size - segments.frames.size, file.size)
        )
        assertEquals(
            "The song left the queue",
            0,
            app.downloads.list.waiting() + app.downloads.list.failed()
        )
        val lines = logged(from)
        assertTrue("$lines", lines.any { it.startsWith("download started: asked ") })
        assertTrue(
            "$lines",
            lines.any {
                it.matches(Regex("download interrupted at \\d+%: \\w+, retrying from there"))
            }
        )
        assertTrue("$lines", lines.any { it.matches(Regex("download saved after \\d+ s")) })
    }

    // Fixes: Interrupted downloads starting over from the beginning
    @Test fun theNextTryGoesOnWithTheSegmentsThatArrivedAndKeepsThePercentage() = runBlocking {
        tidal.breaks["seg2.m4s"] = 1
        // The wait before the next try lasts until the test ends it.
        app.downloads.waitScale = 100.0
        val job = async(Dispatchers.Default) { run() }
        // The song waits for its next try now, and the queue shows how far it came.
        withTimeout(20_000) {
            while (PartialDownload.progress(app, track.id) == 0 ||
                app.downloads.transfer.value != null
            ) {
                delay(10)
            }
        }
        assertNull(
            "Nothing is on the device after the broken try",
            app.library.get(track.id)?.localUri
        )
        assertTrue("The song keeps its place in the queue", app.downloads.list.waits(track.id))
        app.downloads.waitScale = 0.0
        app.downloads.nudge()
        job.await()
        assertTrue("The second try succeeds", saved)
        assertEquals(
            "The first segment arrived once, the second try does not fetch it again: ${tidal.log}",
            1,
            tidal.log.count { it.endsWith("/seg1.m4s") }
        )
        assertEquals(
            "The second try goes on with the stream of the first: ${tidal.log}",
            1,
            asked()
        )
        assertEquals(
            "Nothing of the tries is left once the file is whole",
            0,
            PartialDownload.progress(app, track.id)
        )
        assertFalse(app.sources.offlineFile(track.id).exists())
    }

    @Test fun aDownloadWhoseConnectionBreaksOffAtEveryTryFailsAndTheNextSongGoesOn() {
        val from = System.currentTimeMillis()
        val next = track.copy(id = "2200302", title = "Next Walk")
        val _ = app.downloads.list.add(listOf(Download(next)))
        tidal.breaks["seg2.m4s"] = DownloadRetry.TRIES
        try {
            runBlocking { run() }
            assertEquals("interrupted", failure)
            assertTrue(
                logged(from).any {
                    it.startsWith(
                        "${io.github.yyan115.opentune.data.Fault.DOWNLOAD_FAILED.text}: interrupted at "
                    )
                }
            )
            assertEquals(
                "The song had all its tries",
                DownloadRetry.TRIES - 1,
                logged(from).count { it.startsWith("download interrupted at ") }
            )
            assertEquals(
                "A failed download leaves nothing behind",
                0,
                PartialDownload.progress(app, track.id)
            )
            assertFalse(app.sources.offlineFile(track.id).exists())
            assertTrue("The song behind it was saved", app.library.get(next.id)?.onDevice == true)
        } finally {
            app.library.get(next.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
            app.library.removeLocal(next.id)
        }
    }

    @Test fun aBusyServiceIsAskedAgain() {
        tidal.refuse = "playbackinfopostpaywall" to 503
        runBlocking { run() }
        assertEquals(DownloadRetry.TRIES, asked())
        assertTrue("$failure", failure != null)
    }

    @Test fun aSongThatTidalDoesNotHaveFailsAtOnce() {
        tidal.refuse = "playbackinfopostpaywall" to 404
        runBlocking { run() }
        assertEquals(1, asked())
        assertTrue("$failure", failure != null)
    }
}
