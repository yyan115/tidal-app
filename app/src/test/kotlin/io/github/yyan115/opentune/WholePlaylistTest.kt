package io.github.yyan115.opentune

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.data.addAllToPlaylist
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** A new playlist is stored with all its songs or not at all. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WholePlaylistTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val screens = ViewModelStore()

    // The playback service does not run here, and the screens take that as a player that is not
    // there.
    @Before fun noPlayer() = PLAYER_SERVICES.forEach {
        shadowOf(app as Application).declareActionUnbindable(it)
    }

    @After fun close() = screens.clear()

    private fun song(number: Int) = Track("whole-$number", "Song $number", "Artist")

    /** The library takes [songs] songs into a playlist and no more, as a full storage does. */
    private fun fullAfter(songs: Int) = app.library.writableDatabase.execSQL(
        "CREATE TRIGGER full BEFORE INSERT ON playlist_tracks WHEN NEW.position>=$songs " +
            "BEGIN SELECT RAISE(ABORT,'database or disk is full'); END"
    )

    private fun roomAgain() = app.library.writableDatabase.execSQL("DROP TRIGGER full")

    private fun names() = app.library.playlists().map { it.title to it.trackIds.size }

    // Fixes: Playlist left with a part of its songs when the storage is full
    // Fixes the kind (table): Playlist left with a part of its songs when the storage is full
    @Test fun aRestoredPlaylistHasAllItsSongsOrIsNotThere() {
        val list = app.library.createPlaylist("Whole")
        (1..SONGS).forEach { app.library.addToPlaylist(list.id, song(it)) }
        val backup = ByteArrayOutputStream().also(BackupManager(app)::write).toByteArray()
        app.library.deletePlaylist(list.id)
        for (songs in 0 until SONGS) {
            fullAfter(songs)
            val restored = runCatching {
                BackupManager(app).restore { ByteArrayInputStream(backup) }
            }
            assertTrue("A full storage after $songs songs", restored.isFailure)
            assertEquals("After $songs songs", emptyList<Pair<String, Int>>(), names())
            roomAgain()
        }
        val _ = BackupManager(app).restore { ByteArrayInputStream(backup) }
        assertEquals(listOf("Whole" to SONGS), names())
    }

    // Fixes: Playlist left with a part of its songs when the storage is full
    @Test fun aPlaylistMadeForASongHasTheSongOrIsNotThere() {
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        shadowOf(Looper.getMainLooper()).idle()
        fullAfter(0)
        val _ = model.createPlaylist("Whole", song(1))
        val refused = app.getString(R.string.notify_playlist_not_saved)
        runUntil("the message") { model.state.value.message == refused }
        assertEquals(emptyList<Pair<String, Int>>(), names())
        roomAgain()
        val _ = model.createPlaylist("Whole", song(1))
        runUntil("the playlist") { names() == listOf("Whole" to 1) }
    }

    /**
     * The screens read the library on the main thread. A long queue takes seconds to store, and
     * they get the library while it is stored, and see the playlist with all its songs or not.
     */
    @Test fun aScreenReadsWhileALongQueueIsSaved() {
        val queue = (1..LONG).map(::song)
        val done = AtomicBoolean()
        val seen = mutableSetOf<Pair<Int, Int>>()
        // How many of the first and the last song are stored tells how far the save is.
        val ends = listOf(queue.first().id, queue.last().id)
        val reader = Thread {
            while (!done.get()) {
                seen += synchronized(app.library) {
                    app.library.songs(ends).size to
                        app.library.playlists().sumOf { it.trackIds.size }
                }
                // A reader without a pause can keep the library from the save on a slow machine.
                Thread.sleep(1)
            }
        }
        reader.start()
        val _ = app.library.addAllToPlaylist(queue) { app.library.createPlaylist("Long") }
        done.set(true)
        reader.join()
        assertEquals(listOf("Long" to LONG), names())
        assertEquals(
            "A part of a playlist was seen",
            emptyList<Int>(),
            seen.map { it.second }
                .filterNot { it == 0 || it == LONG }
        )
        assertTrue("The library was not free: $seen", seen.any { it.first == 1 })
    }

    private companion object {
        const val SONGS = 3
        const val LONG = 2_000
    }
}
