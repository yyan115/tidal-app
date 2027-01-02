package io.github.yyan115.opentune

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.google.common.util.concurrent.Futures
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.PartialDownload
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Downloads that wait for Wi-Fi stop when the phone loses its Wi-Fi, also when no stop of Android
 * arrives. The job is refused its notification and nobody stops it, as on Android 12 and later
 * when it starts while the app is in the background. The network of the phone is a real one.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadNetworkRuleTest {
    @get:Rule(order = -4)
    val network = RealNetwork()

    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val list get() = app.downloads.list
    private val songs = (1..3).map { Track("272000$it", "Wi-Fi $it", "Network Artist") }

    @Before fun serveTheStream() {
        queue.changeSettings { it.copy(offline = false, downloadOnWifi = true) }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio += mapOf(
            "init.mp4" to segments.initialization,
            "seg1.m4s" to segments.first,
            "seg2.m4s" to segments.second
        )
        val _ = list.add(songs.map { Download(it) })
    }

    @After fun removeTheFiles() {
        // No song is saved after this, so every file that is saved is found.
        app.downloads.cancelAll()
        tidal.hold = null
        songs.forEach { song ->
            app.library.get(song.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
        }
    }

    /** One run of the job, which works until nothing waits or its network is gone. */
    private suspend fun run() = TestListenableWorkerBuilder<DownloadWorker>(app)
        .setInputData(workDataOf(Downloads.WIFI_ONLY to true))
        .setForegroundUpdater { _, _, _ ->
            Futures.immediateFailedFuture(
                IllegalStateException("Not allowed to start a foreground service")
            )
        }.build().doWork()

    private suspend fun ended(run: Deferred<ListenableWorker.Result>) =
        withTimeout(30_000) { run.await() }

    // Fixes: Downloads set to Wi-Fi only going on over mobile data
    // Fixes: Waiting downloads failing one after another while there is no network
    @Test fun theDownloadsStopWithTheWifiAndGoOnWithIt() = runBlocking {
        assertEquals("The emulator uses its Wi-Fi", RealNetwork.WIFI, network.kind)
        // The server holds the second segment, so the first song runs until the Wi-Fi is gone.
        tidal.hold = "seg2"
        val run = async(Dispatchers.IO) { run() }
        withTimeout(20_000) {
            while (tidal.waiting.get() == 0) delay(20)
        }
        val requests = tidal.log.size
        try {
            network.switchWifiOff()
            assertEquals(ListenableWorker.Result.retry(), ended(run))
            tidal.hold = null
            // Another start of the job without the Wi-Fi ends as well, and no song pays for it.
            repeat(2) { assertEquals(ListenableWorker.Result.retry(), run()) }
            assertEquals("Requests without the Wi-Fi", requests, tidal.log.size)
            assertEquals("Songs that wait", songs.size, list.waiting())
            assertEquals("Songs that failed", 0, list.failed())
            assertTrue(
                "What arrived of the first song is kept",
                PartialDownload.progress(app, songs[0].id) > 0
            )
        } finally {
            tidal.hold = null
            network.restore()
        }
        assertEquals(ListenableWorker.Result.success(), run())
        assertTrue(songs.all { app.library.get(it.id)?.onDevice == true })
        assertEquals(0, list.waiting() + list.failed())
    }

    private fun job() = WorkManager.getInstance(app).getWorkInfosForUniqueWork(Downloads.WORK)
        .get().singleOrNull { !it.state.isFinished }

    private fun until(what: String, seconds: Int, met: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (!met()) {
            assertTrue("After $seconds s: $what, ${job()}", SystemClock.elapsedRealtime() < end)
            Thread.sleep(20)
        }
    }

    // The job runs in the real WorkManager, which counts its starts.
    @Test fun aSecondLossOfTheWifiCostsNoLongerWaitThanTheFirst() {
        assertEquals("The emulator uses its Wi-Fi", RealNetwork.WIFI, network.kind)
        // The server holds the second segment, so the first song runs whenever it can.
        tidal.hold = "seg2"
        try {
            app.downloads.add(listOf(songs[0].copy(id = "2720009")))
            for (loss in 1..2) {
                until("the downloads run", 60) { tidal.waiting.get() > 0 }
                network.switchWifiOff()
                until("the job waits", 40) { job()?.state == WorkInfo.State.ENQUEUED }
                val wait = job()!!.nextScheduleTimeMillis - System.currentTimeMillis()
                assertTrue("The wait after loss $loss: $wait ms", wait <= 10_500)
                // The request of the run that ended leaves the server.
                tidal.hold = null
                until("the server is free", 20) { tidal.waiting.get() == 0 }
                tidal.hold = "seg2"
                network.restore()
            }
        } finally {
            tidal.hold = null
            app.downloads.cancelAll()
            network.restore()
        }
    }
}
