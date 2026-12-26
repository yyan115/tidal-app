package io.github.yyan115.opentune

import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A write that the database refuses, as it does with a full storage, reaches the caller as an
 * error. The caller writes it to the debug log or tells the listener, and nothing counts as stored
 * that is not.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LostWritesTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val song = Track("2700301", "Lost Song", "Lost Artist")

    /** Each write that adds a row, with the table that refuses it. */
    private val writes = listOf<Triple<String, String, (LibraryStore) -> Unit>>(
        Triple("a play", "plays") { it.recordPlay(song, 60_000) },
        Triple("the plays of a backup", "plays") {
            val _ = it.importPlays(listOf(LibraryStore.PlayEntry(song, 1_000, 60_000)))
        },
        Triple("a listen for the scrobbling server", "pending_scrobbles") {
            it.queueScrobble(1_000, "{}")
        },
        Triple("a song", "tracks") { it.save(song) },
        Triple("a playlist", "playlists") { val _ = it.createPlaylist("Evening") }
    )

    // Fixes: Plays of a backup left out without a message when the storage is full
    // Fixes the kind (table): Plays of a backup left out without a message when the storage is full
    @Test fun aRowThatCannotBeStoredIsAnError() {
        for ((name, table, write) in writes) {
            val database = app.library.writableDatabase
            database.execSQL(
                "CREATE TRIGGER full BEFORE INSERT ON $table " +
                    "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
            )
            assertThrows(name, SQLiteException::class.java) { write(app.library) }
            database.execSQL("DROP TRIGGER full")
            write(app.library)
        }
        assertEquals("Each write works again", 2, app.library.exportPlays().size)
        assertEquals(1, app.library.pendingScrobbles().size)
    }
}
