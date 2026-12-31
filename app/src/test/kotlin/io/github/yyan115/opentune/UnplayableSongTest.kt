package io.github.yyan115.opentune

import android.net.ConnectivityManager
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A song that cannot load for a reason of its own is skipped, and the queue goes on. The player
 * does not wait for it as for a connection that comes back.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class UnplayableSongTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val tidal by lazy {
        val tone = Songs(folder.newFolder(), count = 1, seconds = 60)
        StreamingTidal(tone.file(tone.tracks[0].id).readBytes())
    }

    @Before fun connect() = tidal.connect(stage.app)

    private fun protectedStream(song: Track): Track {
        tidal.protectedSongs += song.id
        return song
    }

    /** A download whose record a stop of the app left [cut]. */
    private fun download(song: Track, cut: String): Track {
        val stored = song.copy(localUri = "opentune-offline:${song.id}")
        stage.app.library.save(stored)
        stage.app.sources.offlineFile(song.id).writeText(cut)
        return stored
    }

    /** Plays [bad] with a song behind it, which has to be heard. */
    private fun assertSkipped(what: String, bad: Track, number: Int) {
        val good = StreamingTidal.songs(1, from = number)[0]
        stage.model.play(listOf(bad, good))
        stage.until("$what: the song behind it plays") {
            stage.queue == listOf(bad.id, good.id) && stage.player.currentMediaItemIndex == 1 &&
                stage.player.currentPosition > 500
        }
    }

    @Test fun aSongWhoseAddressDoesNotArriveWaitsForTheConnection() {
        val songs = StreamingTidal.songs(3)
        tidal.gone = true
        stage.model.play(songs)
        stage.until("the queue is there") { stage.queue == songs.map(Track::id) }
        stage.pass(20_000)
        assertEquals("the song waits", 0, stage.player.currentMediaItemIndex)
        tidal.gone = false
        val manager = stage.app.getSystemService(ConnectivityManager::class.java)
        val now = checkNotNull(manager.activeNetwork)
        shadowOf(manager).networkCallbacks.toList().forEach { it.onAvailable(now) }
        stage.until("the first song is heard when the connection is back") {
            stage.player.currentMediaItemIndex == 0 && stage.player.currentPosition > 500
        }
    }

    /** One more try tells a fault of the song from one that passes by, as a busy database. */
    @Test fun aFaultThatIsGoneAtTheSecondTryLeavesTheSong() {
        val songs = StreamingTidal.songs(2)
        tidal.protectedOnce += songs[0].id
        stage.model.play(songs)
        stage.until("a song is heard") { stage.player.currentPosition > 500 }
        assertEquals("the first song", 0, stage.player.currentMediaItemIndex)
    }

    // Fixes: Playback waiting and stopping at a protected or damaged song in place of skipping it
    @Test fun aProtectedSongIsSkipped() {
        assertSkipped("a protected stream", protectedStream(StreamingTidal.songs(1)[0]), 1)
    }

    // Fixes the kind (table): Playback waiting and stopping at a protected or damaged song in place of skipping it
    @Test fun everyFaultOfASongItselfSkipsIt() {
        val songs = StreamingTidal.songs(3)
        val faults = listOf(
            "a protected stream" to protectedStream(songs[0]),
            "a record of a download that was cut" to download(songs[1], "{\"mime\":"),
            "a record of a download without its fields" to download(songs[2], "{}")
        )
        for ((number, fault) in faults.withIndex()) {
            val (what, song) = fault
            assertSkipped(what, song, songs.size + number)
        }
    }
}
