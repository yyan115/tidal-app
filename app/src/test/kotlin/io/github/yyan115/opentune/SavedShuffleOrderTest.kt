package io.github.yyan115.opentune

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.SavedQueueFiles
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The order from before shuffle in a saved queue from which a sign-out takes songs. */
@RunWith(RobolectricTestRunner::class)
class SavedShuffleOrderTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val songs = List(3) { Track("$it", "Song $it", "Artist") }

    @Test fun theSongsThatStayKeepTheirOrderFromBeforeShuffle() {
        val queue = QueueSnapshot(
            listOf(2, 0, 1).map { JsonCodec.storeTrack(songs[it]) },
            listOf(false, false, false),
            0,
            0,
            true,
            0,
            listOf(1, 2, 0)
        )
        val files = SavedQueueFiles(app as Context)
        check(files.newQueue(queue).commit())
        files.keepOnly(app.debugLog) { it.id != "0" }
        val kept = checkNotNull(SavedQueue.read(files.values()) { JsonCodec.decodeTracks(it) })
        assertEquals(listOf("2", "1"), kept.tracks.map(Track::id))
        assertEquals("The order from before shuffle", listOf(1, 0), kept.order)
    }
}
