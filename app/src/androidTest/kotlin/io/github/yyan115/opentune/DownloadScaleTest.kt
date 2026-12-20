package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import android.os.Debug
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The same download of a whole page at the size of an album and at the size of a library of ten thousand songs. Every song goes through the real
 * queue, the real job and the screen of the queue, from a fake service on the device into the download folder. The queue may cost the same memory for
 * each song whatever its length: a design that reads the whole queue at every change costs more for each song the longer the queue is.
 *
 * Every check queues all the sizes and downloads the first songs. The runner argument `scaleSongs` names the sizes of which every song is downloaded,
 * such as `500,1000`. The nightly run names all of them, and the largest one takes most of an hour.
 */
@UnstableApi
@RunWith(Parameterized::class)
class DownloadScaleTest(private val size: Int) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} songs")
        fun sizes() = listOf(8, 500, 1_000, 5_000, 10_000)

        /** What the app may keep in memory for the queue, on top of what it holds before. */
        private const val MAX_GROWTH_MB = 24

        /** What the app may allocate in kilobytes for a song that it downloads, with the fake service of the test, and for a song that it queues. */
        private const val MAX_TRANSFER_KB = 8_192
        private const val MAX_QUEUED_KB = 32
    }

    @get:Rule(order = 0)
    val tidal = FakeTidal()

    @get:Rule(order = 1)
    val queue = EmptyDownloadQueue()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val songs = (1..size).map {
        Track(
            "9${it.toString().padStart(6, '0')}",
            "Song $it of a long list",
            "Scale Artist",
            "Scale Album",
            "album-9",
            null,
            215_000
        )
    }

    @Before fun serveTheStream() {
        app.settings.update { it.copy(offline = false, downloadOnWifi = false, welcomeDone = true) }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio +=
            mapOf(
                "init.mp4" to segments.initialization,
                "seg1.m4s" to segments.first,
                "seg2.m4s" to segments.second
            )
        tidal.logs = { it.contains("playbackinfopostpaywall") }
    }

    @After fun removeTheFiles() {
        queue.clear()
        val saved = app.library.localTracks().filter { it.album == "Scale Album" }
        saved.forEach { runCatching { app.downloadFiles.delete(Uri.parse(it.localUri)) } }
        val ids = saved.map { it.id }
        app.library.writableDatabase.run {
            ids.chunked(500).forEach { part ->
                val marks = part.joinToString(",") { "?" }
                delete("download_files", "track_id IN ($marks)", part.toTypedArray())
                delete("tracks", "id IN ($marks)", part.toTypedArray())
            }
        }
    }

    /** The memory that the app holds now, without what is free to be collected. */
    private fun held(): Long {
        Runtime.getRuntime().gc()
        return Runtime.getRuntime().let {
            it.totalMemory() -
                it.freeMemory()
        }
    }
    private fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()

    /** Opens the page of the queue, downloads the list and follows it until [until] songs were asked for. Then [check] runs while the screen is open. */
    private fun download(until: Int, check: () -> Unit) {
        val intent = Intent(
            app,
            MainActivity::class.java
        ).setAction(
            Intent.ACTION_MAIN
        ).addCategory(Intent.CATEGORY_LAUNCHER).putExtra(MainActivity.EXTRA_DOWNLOAD_QUEUE, true)
        ActivityScenario.launch<MainActivity>(intent).use { screen ->
            val before = held()
            val allocatedBefore = allocated()
            val started = System.currentTimeMillis()
            screen.onActivity {
                ViewModelProvider(it)[MainViewModel::class.java].downloadAll(songs)
            }
            var most = before
            var asked = 0
            var moved = started
            while (asked < until) {
                Thread.sleep(if (until <= 500) 50 else 1_000)
                most = maxOf(most, held())
                if (tidal.log.size >
                    asked
                ) {
                    asked = tidal.log.size
                    moved = System.currentTimeMillis()
                }
                if (System.currentTimeMillis() - moved >
                    60_000
                ) {
                    throw AssertionError(
                        "The queue stands still after $asked of $until songs: ${app.downloads.list.waiting()} wait, ${app.downloads.list.failed()} failed, ${app.downloads.transfer.value}"
                    )
                }
            }
            check()
            val growth =
                (most - before) / 1024 / 1024
            val allocated =
                (allocated() - allocatedBefore) / 1024
            val allowed = until.toLong() * MAX_TRANSFER_KB + size.toLong() * MAX_QUEUED_KB
            Log.i(
                "DownloadScaleTest",
                "$until of $size songs: ${(System.currentTimeMillis() - started) / 1000} s, $growth MB held at most, $allocated KB allocated of $allowed"
            )
            assertEquals("Downloads that failed", 0, app.downloads.list.failed())
            assertTrue("The queue of $size songs held $growth MB", growth <= MAX_GROWTH_MB)
            assertTrue(
                "The queue of $size songs allocated $allocated KB for $until downloads",
                allocated <= allowed
            )
        }
    }

    /** The songs that the service was asked for, in order. */
    private fun asked() = tidal.log.toList().map {
        it.substringAfter("tracks/").substringBefore('/')
    }

    // Fixes: Crash with thousands of songs in the download queue
    @Test fun theFirstSongsArriveAndTheRestWaitsWithinTheMemory() {
        val first = minOf(size, 8)
        download(first) {}
        assertEquals(
            "The songs were fetched in order",
            songs.take(first).map {
                it.id
            },
            asked().take(first)
        )
        app.downloads.cancelAll()
        assertEquals("Downloads that still wait after Cancel all", 0, app.downloads.list.waiting())
    }

    // Fixes: Crash with thousands of songs in the download queue
    @Test fun everySongIsSavedOnceAndInOrderWithinTheMemory() {
        val sizes =
            InstrumentationRegistry.getArguments().getString("scaleSongs")?.split(",")?.map {
                it.trim().toInt()
            }
                ?: listOf(8)
        assumeTrue("This size runs in the nightly run", size in sizes)
        download(size) {
            val end = System.currentTimeMillis() + 30_000
            while (app.downloads.list.waiting() > 0 &&
                System.currentTimeMillis() < end
            ) {
                Thread.sleep(50)
            }
            assertEquals("Downloads that still wait", 0, app.downloads.list.waiting())
        }
        assertEquals("The songs were fetched once and in order", songs.map { it.id }, asked())
        assertEquals(
            "The songs on the device",
            size,
            app.library.localTracks().count {
                it.album ==
                    "Scale Album"
            }
        )
    }
}
