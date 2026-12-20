package io.github.yyan115.opentune

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A text can end in half a sign, such as half an emoji, when a service or a tag cuts it at a number
 * of characters. The database joins that half with the sign after it, which damaged the stored
 * song, and the app stopped each time that it read its library.
 */
@RunWith(AndroidJUnit4::class)
class StoredTextTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "stored-text-test.db"
    private lateinit var store: LibraryStore

    @Before fun open() {
        context.deleteDatabase(name)
        store = LibraryStore(context, name)
    }

    @After fun close() {
        store.close()
        context.deleteDatabase(name)
    }

    private val half = Char(0xD83D)
    private val unreadable = Char(0xFFFD)

    // Fixes: Crash with a song title that ends in half an emoji
    @Test fun aSongWhoseTitleEndsInHalfASignIsStoredAndReadBack() {
        val song = Track("1", "Night Walk $half", "Artist $half", "Album", addedAt = 5)
        store.setFavorite(song, true)
        store.recordPlay(song, 60_000, 1_000)
        val stored = store.favorites().single()
        assertEquals("Night Walk $unreadable", stored.title)
        assertEquals("Artist $unreadable", stored.artist)
        assertEquals("1", store.exportPlays().single().track.id)
        store.cache("account", "page", "{\"title\":\"Mix $half\"}")
        assertEquals("{\"title\":\"Mix $unreadable\"}", store.cache("account", "page"))
        assertEquals("Walks $unreadable", store.createPlaylist("Walks $half").title)
    }

    // Fixes: Crash with a song title that ends in half an emoji
    @Test fun aDamagedSongOfAnEarlierVersionIsPassedOver() {
        for (id in listOf("1", "2", "3")) {
            store.setFavorite(Track(id, "Song $id", "Artist", addedAt = 5), true)
            store.recordPlay(Track(id, "Song $id", "Artist", addedAt = 5), 60_000, 1_000)
        }
        store.writableDatabase.update(
            "tracks",
            ContentValues().apply {
                put("payload", "{\"id\":\"2\",\"title\":\"Song ,\"artist\":\"Artist\"}")
            },
            "id=?",
            arrayOf("2")
        )
        assertEquals(listOf("3", "1"), store.favorites().map { it.id })
        assertEquals(setOf("1", "3"), store.exportPlays().map { it.track.id }.toSet())
        assertEquals(setOf("1", "3"), store.topTracks(0).map { it.track.id }.toSet())
        assertNull(store.get("2"))
        // The next answer of the service brings the song back.
        store.save(Track("2", "Song 2", "Artist", addedAt = 5))
        assertEquals(listOf("3", "2", "1"), store.favorites().map { it.id })
    }
}
