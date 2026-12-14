package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.DownloadWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** A download whose connection breaks off runs again, and counts as failed only when it broke off at every try. The service is a fake one on the device. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadConnectionTest {
    @get:Rule val tidal = FakeTidal()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OpenTuneApp
    private val track = Track("2200301", "Broken Walk", "Connection Artist")
    private lateinit var segments: FlacSegments
    private val work = UUID.randomUUID()

    @Before fun serveTheStream() {
        app.settings.update { it.copy(offline = false) }
        // A download waits for the ones that are queued before it, so none may be left from an earlier test.
        androidx.work.WorkManager.getInstance(app).cancelAllWorkByTag("audio-download").result.get()
        segments = FlacSegments()
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio["init.mp4"] = segments.initialization
        tidal.audio["seg1.m4s"] = segments.first
        tidal.audio["seg2.m4s"] = segments.second
    }

    @After fun clean() {
        app.library.get(track.id)?.localUri?.let { runCatching { app.downloadFiles.delete(Uri.parse(it)) } }
        app.library.removeLocal(track.id)
        DownloadRetry.forget(work)
        // What a broken try kept is removed, so the next test starts without it.
        io.github.yyan115.opentune.data.PartialDownload(app, track.id).drop()
    }

    /** One run of the same work, as WorkManager runs it again after a retry. */
    private fun run(): Result = runBlocking {
        TestListenableWorkerBuilder<DownloadWorker>(app).setId(work).setInputData(workDataOf("track" to JsonCodec.encodeTrack(track).toString())).build().doWork()
    }

    /** The lines of the debug log about downloads and errors since [from]. */
    private fun logged(from: Long) = app.debugLog.entries().filter { it.at >= from && it.category in setOf(DebugLog.Category.DL, DebugLog.Category.ERROR) }.map { it.text }

    @Test fun aDownloadWhoseConnectionBrokeOffRunsAgainAndSucceeds() {
        val from = System.currentTimeMillis()
        tidal.breaks["seg2.m4s"] = 1
        assertEquals(Result.retry(), run())
        assertNull("Nothing is on the device after the broken try", app.library.get(track.id)?.localUri)
        val second = run()
        assertTrue("$second", second is Result.Success)
        val file = app.contentResolver.openInputStream(Uri.parse(app.library.get(track.id)!!.localUri))!!.use { it.readBytes() }
        assertArrayEquals("The file holds the whole audio", segments.frames, file.copyOfRange(file.size - segments.frames.size, file.size))
        val lines = logged(from)
        assertTrue("$lines", lines.any { it.startsWith("download started: asked ") })
        assertTrue("$lines", lines.any { it.matches(Regex("download interrupted at \\d+%: \\w+, retrying from there")) })
        assertTrue("$lines", lines.any { it.matches(Regex("download saved after \\d+ s")) })
    }

    // Fixes: Interrupted downloads starting over from the beginning
    @Test fun theNextTryGoesOnWithTheSegmentsThatArrivedAndKeepsThePercentage() {
        tidal.breaks["seg2.m4s"] = 1
        assertEquals(Result.retry(), run())
        val kept = io.github.yyan115.opentune.data.PartialDownload.progress(app, track.id)
        assertTrue("The percentage of the first try is kept while the download waits: $kept", kept > 0)
        assertTrue("The second run succeeds", run() is Result.Success)
        assertEquals("The first segment arrived once, the second try does not fetch it again: ${tidal.log}", 1, tidal.log.count { it.endsWith("/seg1.m4s") })
        assertEquals("The second try goes on with the stream of the first: ${tidal.log}", 1, tidal.log.count { it.contains("playbackinfopostpaywall") })
        assertEquals("Nothing of the tries is left once the file is whole", 0, io.github.yyan115.opentune.data.PartialDownload.progress(app, track.id))
        assertTrue(!app.sources.offlineFile(track.id).exists())
    }

    @Test fun aDownloadWhoseConnectionBreaksOffAtEveryTryFails() {
        val from = System.currentTimeMillis()
        tidal.breaks["seg2.m4s"] = DownloadRetry.TRIES
        repeat(DownloadRetry.TRIES - 1) { assertEquals("Try ${it + 1}", Result.retry(), run()) }
        val last = run()
        assertEquals("interrupted", (last as Result.Failure).outputData.getString("error"))
        assertTrue(logged(from).any { it.startsWith("${io.github.yyan115.opentune.data.Fault.DOWNLOAD_FAILED.text}: interrupted at ") })
        assertEquals("A failed download leaves nothing behind", 0, io.github.yyan115.opentune.data.PartialDownload.progress(app, track.id))
        assertTrue(!app.sources.offlineFile(track.id).exists())
    }

    @Test fun aBusyServiceIsAskedAgain() {
        tidal.refuse = "playbackinfopostpaywall" to 503
        assertEquals(Result.retry(), run())
    }

    @Test fun aSongThatTidalDoesNotHaveFailsAtOnce() {
        tidal.refuse = "playbackinfopostpaywall" to 404
        assertTrue(run() is Result.Failure)
    }
}
