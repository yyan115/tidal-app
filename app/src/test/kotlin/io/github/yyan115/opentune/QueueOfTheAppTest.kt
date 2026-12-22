package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.manualMarks
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * The queue from the model of the screens to the player service, both as the app runs them. The
 * test is the main thread, so nothing of the main thread runs until the test lets it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueOfTheAppTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    // The player skips a song that it cannot play, and a test then finds it at another song than
    // the one that it started with. So every song has the sound of this file.
    private val sound by lazy {
        Uri.fromFile(Songs(app.filesDir, count = 1, seconds = 60).file("song-0")).toString()
    }
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var model: MainViewModel
    private val models = ViewModelStore()

    @Before fun open() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        )
        model = MainViewModel(app)
        models.put("model", model)
        until("the screen knows the player") { model.state.value.playback.known }
    }

    @After fun close() {
        // The process keeps what a test leaves behind, so no test leaves its songs in the queue.
        model.stopPlayback()
        untilBothHold(emptyList())
        models.clear()
        service.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            "The player could not play a song",
            emptyList<String>(),
            app.debugLog.entries().map { it.text }.filter { "skipping to next song" in it }
        )
    }

    private val held get() = checkNotNull(PlaybackService.openSession).player

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun songs(count: Int, name: String = "Song"): List<Track> = List(count) {
        Track("local:$name-$it", "$name $it", "Artist", "Album", localUri = sound)
    }

    private fun heldIds() = List(held.mediaItemCount) { held.getMediaItemAt(it).mediaId }

    private fun shownIds() = model.state.value.playback.queue.map(Track::id)

    private fun untilBothHold(ids: List<String>) =
        until("a queue of ${ids.size} songs") { heldIds() == ids && shownIds() == ids }

    /** A list of songs that counts how many of them the main thread reads. */
    private class WatchedSongs(private val songs: List<Track>) : AbstractList<Track>() {
        private val main = Thread.currentThread()
        var readByMain = 0

        override val size = songs.size

        override fun get(index: Int): Track {
            if (Thread.currentThread() === main) readByMain++
            return songs[index]
        }
    }

    // Fixes: Slow start of a play queue with thousands of songs
    @Test fun theMainThreadDoesNotBuildALongQueue() {
        val songs = songs(10_000)
        val watched = WatchedSongs(songs)
        model.play(watched, 7)
        untilBothHold(songs.map(Track::id))
        assertTrue("${watched.readByMain} songs were read", watched.readByMain < 10)
        assertEquals(7, held.currentMediaItemIndex)
        assertEquals(7, model.state.value.playback.index)
        assertTrue(held.playWhenReady)
    }

    // Fixes the kind (table): Slow start of a play queue with thousands of songs
    @Test fun theMainThreadBuildsNoQueueHoweverItStarts() {
        // Without a wish of its own, a list keeps the shuffle that the player has.
        val wishes = listOf(false, null, true, null)
        for (start in listOf(0, 7, 199)) {
            for ((row, shuffle) in wishes.withIndex()) {
                val songs = songs(200, "Start $start row $row")
                val watched = WatchedSongs(songs)
                model.play(watched, start, shuffle = shuffle)
                until("the queue from song $start with shuffle $shuffle") {
                    held.currentMediaItem?.mediaId == songs[start].id && shownIds() == heldIds()
                }
                assertTrue("${watched.readByMain} songs were read", watched.readByMain < 10)
                assertEquals(songs.map(Track::id).toSet(), heldIds().toSet())
                assertEquals(row >= 2, held.shuffleModeEnabled)
                assertEquals(if (row >= 2) 0 else start, held.currentMediaItemIndex)
            }
        }
    }

    @Test fun whatTheListenerDoesWhileAQueueIsBuiltComesAfterIt() {
        val songs = songs(2_000)
        val added = songs(1, "Added").single()
        model.play(songs)
        model.queue(added)
        model.moveQueue(1, 2_000)
        model.removeQueue(0)
        model.togglePlay()
        untilBothHold(songs.drop(1).map(Track::id) + added.id)
        assertEquals("Only the added song is marked", 1, held.manualMarks().count { it })
    }

    @Test fun theLastOfTwoQueuesPlays() {
        model.play(songs(3_000, "First"))
        val second = songs(3, "Second")
        model.play(second, 1)
        untilBothHold(second.map(Track::id))
        assertEquals(1, held.currentMediaItemIndex)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(second.map(Track::id), heldIds())
    }

    @Test fun aQueueThatIsEmptiedWhileItIsBuiltStaysEmpty() {
        model.play(songs(3_000))
        model.stopPlayback()
        val after = songs(1, "After")
        model.play(after)
        untilBothHold(after.map(Track::id))
    }

    @Test fun aShuffledQueueStartsWithTheChosenSongAndHoldsEverySongOnce() {
        val songs = songs(1_000)
        model.play(songs, 400, shuffle = true)
        until("the shuffled queue") {
            held.mediaItemCount == 1_000 && held.getMediaItemAt(0).mediaId == songs[400].id &&
                heldIds().drop(1) != songs.map(Track::id) - songs[400].id && shownIds() == heldIds()
        }
        assertEquals(songs.map(Track::id).toSet(), heldIds().toSet())
        assertTrue(held.shuffleModeEnabled)
        assertEquals(0, held.currentMediaItemIndex)
        model.toggleShuffle()
        until("the order of the list") {
            heldIds() == listOf(songs[400].id) + (songs.map(Track::id) - songs[400].id)
        }
    }

    @Test fun aSongAddedToAnEmptyQueuePlays() {
        val song = songs(1).single()
        model.queue(song)
        model.queue(songs(1, "Next").single())
        untilBothHold(listOf(song.id, "local:Next-0"))
    }
}
