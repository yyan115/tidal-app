package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadWorker
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A download does not depend on its notification, and one song transfers at a time, also when
 * Android starts a job while another one still ends.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadWorkerTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val track = Track("2200010", "Background Song", "Worker test")

    @Test fun aDownloadGoesOnWhenAndroidRefusesItsNotification() {
        assumeTrue("This test needs a device without an account", !app.tidal.signedIn)
        app.settings.update { it.copy(offline = false, downloadOnWifi = false) }
        val _ = app.downloads.list.add(listOf(Download(track)))
        // Android 12 and later refuse the foreground service of work that starts while the app is
        // in the background.
        val worker = TestListenableWorkerBuilder<DownloadWorker>(app)
            .setForegroundUpdater { _, _, _ ->
                Futures.immediateFailedFuture(
                    IllegalStateException("Not allowed to start a foreground service")
                )
            }
            .build()
        val result = runBlocking { worker.doWork() }
        assertTrue("The job ends when nothing waits", result is ListenableWorker.Result.Success)
        // Nobody is signed in, so the download ends at the request for the stream, which comes
        // after the notification.
        assertEquals(
            listOf(Download(track, failed = true, error = "problem:SIGN_IN_REQUIRED:401")),
            app.downloads.list.rows(0, 10)
        )
    }

    @Test fun onlyOneSongTransfersAtATimeWhenSeveralJobsRun() {
        assumeTrue("This test needs a device without an account", !app.tidal.signedIn)
        app.settings.update { it.copy(offline = false, downloadOnWifi = false) }
        val _ = app.downloads.list.add(
            (0 until 8).map {
                Download(track.copy(id = "22000${20 + it}"))
            }
        )
        val inside = AtomicInteger()
        val peak = AtomicInteger()
        val timer = Executors.newSingleThreadScheduledExecutor()

        // A download shows its notification when it starts. The notification takes a moment here,
        // so that two downloads would overlap.
        fun worker() = TestListenableWorkerBuilder<DownloadWorker>(app)
            .setForegroundUpdater { _, _, _ ->
                val now = inside.incrementAndGet()
                peak.updateAndGet { maxOf(it, now) }
                SettableFuture.create<Void?>().also { future ->
                    timer.schedule({
                        inside.decrementAndGet()
                        future.set(null)
                    }, 200, TimeUnit.MILLISECONDS)
                }
            }.build()
        try {
            runBlocking {
                (1..4).map { async(Dispatchers.Default) { worker().doWork() } }.awaitAll()
            }
        } finally {
            timer.shutdownNow()
        }
        assertEquals("Two downloads transferred at the same time", 1, peak.get())
        assertEquals("Every song had its turn", 8, app.downloads.list.failed())
    }
}
