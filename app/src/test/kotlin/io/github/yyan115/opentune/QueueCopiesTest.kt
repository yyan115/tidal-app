package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A queue and the lists on the screens hold copies of songs. A copy that was taken before the file
 * of its song changed stores no old address again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueCopiesTest {
    private companion object {
        const val PLAYLIST = "put into a playlist"
    }

    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val library get() = app.library

    private fun download(id: String, address: String) =
        Track(id, "Download", "Artist", localUri = address, quality = "FLAC")

    // Fixes: Removed download back, or a newer one lost, after a song of the queue played
    @Test fun aQueuedSongThatPlaysBringsNoOldFileBack() {
        val song = download("18001", "file:///one.flac")
        library.saveDownload(song, "key-one")
        val queued = checkNotNull(library.get(song.id))
        library.removeLocal(song.id)
        library.played(queued)
        library.recordPlay(queued, 90_000)
        assertEquals(null, library.get(song.id)?.localUri)
        library.saveDownload(song.copy(localUri = "file:///two.flac"), "key-two")
        library.played(queued)
        library.recordPlay(queued, 90_000)
        assertEquals("file:///two.flac", library.get(song.id)?.localUri)
    }

    /** Every way in which a copy of a song is stored. */
    private val stores: Map<String, (Track) -> Unit> = mapOf(
        "played" to { copy -> library.played(copy) },
        "counted as played" to { copy -> library.recordPlay(copy, 90_000) },
        "saved" to { copy -> library.setFavorite(copy, true) },
        "no longer saved" to { copy -> library.setFavorite(copy, false) },
        PLAYLIST to { copy ->
            library.addToPlaylist(library.createPlaylist("Mix ${copy.id}").id, copy)
        },
        "brought back by a backup" to { copy ->
            val _ = library.importPlays(listOf(LibraryStore.PlayEntry(copy, 1_000, 90_000)))
        },
        "kept at a sign-out" to { copy -> library.forgetAccount("1", listOf(copy)) }
    )

    // Fixes the kind (table): Removed download back, or a newer one lost, after a song of the queue played
    @Test fun noCopyOfASongStoresAnOldFile() {
        stores.entries.forEachIndexed { number, (way, store) ->
            val removed = download("1810$number", "file:///removed.flac")
            val renewed = download("1820$number", "file:///old.flac")
            val file = Track("local:18$number", "Old name", "Me", localUri = "file:///own.flac")
            val gone = Track("local:19$number", "Gone", "Me", localUri = "file:///gone.flac")
            library.saveDownload(removed, "removed-$number")
            library.saveDownload(renewed, "old-$number")
            library.save(file)
            library.save(gone)
            library.removeLocal(removed.id)
            library.saveDownload(renewed.copy(localUri = "file:///new.flac"), "new-$number")
            library.save(file.copy(title = "New name"))
            library.removeLocal(gone.id)
            listOf(removed, renewed, file).forEach(store)
            // A playlist says that the file is gone, see LibraryStore.addToPlaylist.
            if (way == PLAYLIST) {
                val _ = assertThrows(ServiceException::class.java) { store(gone) }
            } else {
                store(gone)
            }
            assertEquals("$way: a removed download", null, library.get(removed.id)?.localUri)
            assertEquals(
                "$way: a download made again",
                "file:///new.flac",
                library.get(renewed.id)?.localUri
            )
            assertEquals("$way: a file read again", "New name", library.get(file.id)?.title)
            assertEquals("$way: a file that left the library", null, library.get(gone.id))
            val listed = library.playlists().flatMap { it.trackIds }.toSet()
            assertEquals("$way: a playlist names no file that left", false, gone.id in listed)
        }
    }
}
