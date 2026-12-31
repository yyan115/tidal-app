package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.ui.ListPosition
import io.github.yyan115.opentune.ui.MainViewModel
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * What the library says about a download: the day on which it came to the device, which the list
 * of the device is sorted by, and the format of its audio.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadRecordTest {
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext<OpenTuneApp>()
    )

    private fun stage(segments: Boolean = true) =
        DownloadStage(segments, picked = false, renames = true)

    /** Downloads [song] as a tap on Download does. */
    private fun DownloadStage.download(song: Track) {
        app.downloads.add(listOf(song))
        run()
        assertTrue(log().toString(), saved)
    }

    private fun DownloadStage.newestFirst() = app.library.localTracks().map { it.id }

    // Fixes: Wrong order of downloads under Recently added
    @Test fun aDownloadOfASongThatWasSavedLongAgoIsTheNewestOfTheDevice() = stage().use {
        val earlier = Track(
            "1",
            "Earlier",
            "Artist",
            localUri = "content://stored/1",
            addedAt = System.currentTimeMillis() - 60_000
        )
        it.app.library.save(earlier)
        it.download(it.song.copy(addedAt = 1_000))
        assertEquals(listOf(it.song.id, earlier.id), it.newestFirst())
    }

    // Fixes: Wrong order of downloads under Recently added
    // Fixes the kind (table): Wrong order of downloads under Recently added
    @Test fun aCopyOfADownloadFromAPageKeepsTheDayOfTheDownload() = stage().use { stage ->
        stage.download(stage.song)
        val downloaded = checkNotNull(stage.app.library.get(stage.song.id)).addedAt
        val library = stage.app.library
        val playlist = library.createPlaylist("Night drives")
        val uses = listOf<Pair<String, (Track) -> Unit>>(
            "played" to library::played,
            "listened to" to { library.recordPlay(it, 30_000) },
            "added to a playlist" to { library.addToPlaylist(playlist.id, it) },
            "a play from a backup" to {
                val _ = library.importPlays(listOf(LibraryStore.PlayEntry(it, 1_000, 30_000)))
            }
        )
        val dates = uses.map { (name, use) ->
            // A page gives its songs the time at which it was read.
            use(stage.song.copy(addedAt = System.currentTimeMillis() + 60_000))
            name to library.get(stage.song.id)?.addedAt
        }
        assertEquals(uses.map { it.first to downloaded }, dates)
    }

    private fun until(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(1)
        }
    }

    @Test fun aDownloadedHeartKeepsTheMonthOfTheHeartInTheListOfSongs() {
        val stage = PageStage(total = 1)
        stage.hearts = 1
        stage.connect()
        val _ = stage.app.library.writableDatabase.delete("tracks", null, null)
        val model = MainViewModel(stage.app)
        until { model.state.value.library.read }
        model.sync()
        until { model.state.value.favorites.isNotEmpty() }
        val heart = model.state.value.favorites.single()
        stage.app.library.saveDownload(heart.copy(localUri = "content://downloads/1"), "key-1")
        until { model.state.value.favorites.singleOrNull()?.onDevice == true }
        assertEquals(
            ListPosition.month(heart.addedAt),
            ListPosition.month(model.state.value.favorites.single().addedAt)
        )
    }

    @Test fun aDownloadOfAnEarlierVersionKeepsItsDayWhenItMovesIntoAFile() = stage().use {
        it.makeOld()
        val day = it.app.library.get(it.song.id)?.addedAt
        it.move()
        assertTrue("The download moved", !it.old)
        assertEquals(day, it.app.library.get(it.song.id)?.addedAt)
    }

    // Fixes: Format missing for a download that TIDAL sends as one file
    // Fixes the kind (table): Format missing for a download that TIDAL sends as one file
    @Test fun aDownloadKeepsTheFormatThatTidalSentHoweverItArrives() {
        val kept = listOf(true, false).map { segments ->
            stage(segments).use {
                it.download(it.song)
                val sent = runBlocking { it.app.tidal.stream(it.song.id, AudioQuality.HIGH) }
                assertTrue("TIDAL names the format", sent.qualityLabel.isNotBlank())
                segments to (it.app.library.get(it.song.id)?.quality == sent.qualityLabel)
            }
        }
        assertEquals(listOf(true to true, false to true), kept)
    }
}
