package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LocalFolder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A folder that is renamed or a file that is moved on the phone comes to the next scan as new
 * files. Their songs keep their places in playlists, their plays and their hearts.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class MovedFilesTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val library get() = app.library
    private val storage = FakeStorage.install(app)
    private lateinit var folder: LocalFolder
    private var made = 0

    @Before fun addTheFolder() {
        folder = library.addFolder("${storage.tree}", "Music")
    }

    /** A sound of a length of its own, which no other file of the test has. */
    @IgnorableReturnValue
    private fun put(path: String): ByteArray {
        made++
        return SongFiles.wav(16, 48_000, 4_800 + 480 * made) {
            it
        }.also { val _ = storage.put(path, it) }
    }
    private fun scan() = runBlocking {
        app.folders.rescan(folder)
        val state = withTimeout(30_000) {
            app.folders.scans.first { it[folder.id]?.running != true }
        }[folder.id]
        assertEquals(app.debugLog.entries().takeLast(3).joinToString { it.text }, null, state)
    }

    private fun songs() = library.folderTrackIds(folder.id).mapNotNull(library::get)

    private fun song(title: String) = songs().single { it.title == title }

    /** The listener puts the songs into a playlist, plays them and saves them. */
    private fun keep(songs: List<Track>): String {
        val list = library.createPlaylist("Mix").id
        songs.forEach {
            library.addToPlaylist(list, it)
            library.setFavorite(it, true)
            library.recordPlay(it, 90_000)
        }
        return list
    }

    private fun assertKept(list: String, ids: List<String>, what: String) {
        val played = library.topTracks(0).map { it.track.id }.toSet()
        assertEquals("$what: the playlist", ids, library.playlistTracks(list).map { it.id })
        assertEquals(
            "$what: the saved songs",
            ids.toSet(),
            library.favorites().map {
                it.id
            }.toSet()
        )
        assertEquals("$what: the plays", ids.toSet(), played)
        library.playlistTracks(list).forEach {
            val opened = app.contentResolver.openInputStream(Uri.parse(it.localUri))
            checkNotNull(opened).close()
        }
    }

    // Fixes: Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun aRenamedFolderKeepsItsSongsInPlaylistsPlaysAndSavedSongs() {
        put("Old name/One.wav")
        put("Old name/Two.wav")
        scan()
        val before = listOf(song("One"), song("Two"))
        val list = keep(before)
        storage.move("Old name", "New name")
        scan()
        assertKept(list, before.map { it.id }, "A renamed folder")
        assertEquals(before.map { it.id }.toSet(), library.folderTrackIds(folder.id))
    }

    // Fixes the kind (table): Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun aSongFollowsItsFileWhereverItGoes() {
        data class Move(val what: String, val from: String, val to: String)
        val moves = listOf(
            Move("a renamed folder", "a/Album/One.wav", "a/Albums/One.wav"),
            Move("a file moved into a folder", "b.wav", "b/b.wav"),
            Move("a file moved up", "c/c.wav", "c.wav"),
            Move("a folder moved into another", "d/Album/d.wav", "e/Album/d.wav")
        )
        moves.forEach { put(it.from) }
        scan()
        val kept = moves.map { song(it.from.substringAfterLast('/').substringBeforeLast('.')) }
        val list = keep(kept)
        moves.forEach { storage.move(it.from, it.to) }
        scan()
        assertKept(list, kept.map { it.id }, "Moves")
        assertEquals(kept.size, songs().size)
        // Once more, and back.
        moves.forEach { storage.move(it.to, it.from) }
        scan()
        assertKept(list, kept.map { it.id }, "Back")
        assertEquals(kept.size, songs().size)
    }

    // Fixes: Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun aDeletedCopyGivesItsPlacesToTheCopyThatStays() {
        put("A/Song.wav")
        storage.copy("A/Song.wav", "B/Song.wav")
        scan()
        val deleted = songs().single { it.localUri!!.contains("A%2F") }
        // The copy that stays is in the queue, which holds it as it is now.
        val queued = songs().single { it.localUri!!.contains("B%2F") }
        val list = keep(listOf(deleted))
        storage.remove("A/Song.wav")
        scan()
        assertKept(list, listOf(queued.id), "A deleted copy")
        assertEquals(listOf(queued.id), songs().map { it.id })
        // The queue can still save it, put it into a list and count a play of it.
        library.setFavorite(queued, false)
        val other = library.createPlaylist("Other").id
        library.setFavorite(queued, true)
        library.addToPlaylist(other, queued)
        library.recordPlay(queued, 30_000)
        assertKept(other, listOf(queued.id), "The queued copy")
        assertEquals(2, library.topTracks(0).single().plays)
    }

    // Fixes: Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun songsOfAnEarlierVersionFollowTheirFiles() {
        put("Old name/One.wav")
        put("Old name/Two.wav")
        storage.copy("Old name/Two.wav", "Copy/Two.wav")
        scan()
        // Version 0.8.5 stored no size and no name of a file. The record of the scan has the size.
        songs().forEach { library.save(it.copy(fileSize = 0, fileName = "")) }
        val one = song("One")
        val (copy, two) = songs().filter { it.title == "Two" }
            .partition { it.localUri!!.contains("Copy%2F") }
            .let { (copies, others) -> copies.single() to others.single() }
        val list = keep(listOf(one, two))
        storage.move("Old name/One.wav", "New name/One.wav")
        storage.remove("Old name/Two.wav")
        scan()
        assertKept(list, listOf(one.id, copy.id), "A library of an earlier version")
    }

    @Test fun theAccessToAMovedFileThatWasAddedByHandIsGivenBack() {
        put("One.wav")
        val picked = storage.put("Two.wav", ByteArray(0))
        val _ = storage.put("Two.wav", SongFiles.wav(16, 48_000, 9_600) { it })
        val read = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
        app.contentResolver.takePersistableUriPermission(picked, read)
        val added = runBlocking { app.importer.import(picked, direct = true) }
        scan()
        val list = keep(listOf(added))
        storage.move("Two.wav", "Moved/Two.wav")
        scan()
        assertKept(list, listOf(added.id), "A moved file that was added by hand")
        assertEquals(emptyList<Any>(), app.contentResolver.persistedUriPermissions)
    }

    private fun place(song: Track) = Uri.decode(song.localUri).substringAfterLast("document/root/")

    private fun places(songs: List<Track>) = songs.map(::place).sorted()

    // Fixes: Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun aNewFileWhereARenamedOneWasTakesNoSongAway() {
        put("Album/01.wav")
        put("Album/02.wav")
        scan()
        val kept = listOf(song("01"), song("02"))
        val list = keep(kept)
        storage.move("Album", "Album old")
        scan()
        // A file that cannot be read comes first, as a copy that has not ended does.
        val _ = storage.put("Album/01.wav", ByteArray(4_000) { (it * 31).toByte() })
        scan()
        put("Album/01.wav")
        put("Album/02.wav")
        scan()
        assertEquals(
            listOf("Album old/01.wav", "Album old/02.wav", "Album/01.wav", "Album/02.wav"),
            places(songs())
        )
        assertKept(list, kept.map { it.id }, "A new folder of the old name")
        assertEquals(
            listOf("Album old/01.wav", "Album old/02.wav"),
            places(library.playlistTracks(list))
        )
        storage.remove("Album/01.wav")
        storage.remove("Album/02.wav")
        scan()
        assertEquals(listOf("Album old/01.wav", "Album old/02.wav"), places(songs()))
        assertKept(list, kept.map { it.id }, "The new folder is gone again")
    }

    /** Two sounds of one name, size and length, written at different times. */
    private fun putTwoSounds() {
        val _ = storage.put("A/Song.wav", SongFiles.wav(16, 48_000, 9_600) { it })
        val _ = storage.put("B/Song.wav", SongFiles.wav(16, 48_000, 9_600) { it * 7 })
        storage.date("A/Song.wav", 1_600_000_000_000)
        storage.date("B/Song.wav", 1_700_000_000_000)
    }

    // Fixes the kind (table): Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun aSoundNeverTakesThePlacesOfAnotherOfTheSameNameSizeAndLength() {
        data class Change(val what: String, val make: () -> Unit)
        val changes = listOf(
            Change("the other one stays") {},
            Change("the other one is moved") { storage.move("B/Song.wav", "C/Song.wav") },
            Change("a third one comes") {
                val _ = storage.put("D/Song.wav", SongFiles.wav(16, 48_000, 9_600) { it * 11 })
                storage.date("D/Song.wav", 1_800_000_000_000)
            }
        )
        for (change in changes) {
            putTwoSounds()
            scan()
            val (first, second) = songs().sortedBy(::place)
            val gone = keep(listOf(first))
            val stays = keep(listOf(second))
            change.make()
            storage.remove("A/Song.wav")
            scan()
            assertEquals(change.what, emptyList<Track>(), library.playlistTracks(gone))
            assertKept(stays, listOf(second.id), change.what)
            assertEquals(change.what, 1, library.topTracks(0).single().plays)
            storage.clear()
            app.folders.remove(folder.id)
            library.playlists().forEach { library.deletePlaylist(it.id) }
            library.writableDatabase.delete("plays", null, null)
            folder = library.addFolder("${storage.tree}", "Music")
        }
    }

    @Test fun aFileThatIsGoneStillLeavesAndACopyStaysASongOfItsOwn() {
        put("Gone.wav")
        val sound = put("Stays.wav")
        scan()
        val gone = song("Gone")
        val stays = song("Stays")
        val list = keep(listOf(gone, stays))
        storage.remove("Gone.wav")
        // Another file of the same name, of another length, is another song.
        put("Other/Gone.wav")
        val _ = storage.put("Copy/Stays.wav", sound)
        scan()
        assertEquals(listOf(stays.id), library.playlistTracks(list).map { it.id })
        assertEquals(3, songs().size)
    }
}
