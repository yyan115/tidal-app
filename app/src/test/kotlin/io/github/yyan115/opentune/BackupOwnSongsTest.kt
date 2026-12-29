package io.github.yyan115.opentune

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.data.LibraryStore
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource

/**
 * The songs of the listener's own files in a backup: they keep their places and their plays, and
 * each finds its file again, on this phone or on another one.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BackupOwnSongsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val storage = FakeStorage.install(app)

    /** A file of the device: its name, its length in frames, and its title and artist tags. */
    private data class Song(
        val name: String = "walk.wav",
        val frames: Int = 48_000,
        val title: String? = "Night Walk",
        val artist: String = "Artist",
        val seed: Int = 1,
        val album: String = ""
    )

    private val tidal = Track("424242", "Streamed Song", "Some Artist", "Some Album", "9")

    private fun put(song: Song): Uri {
        // A name can have the folder of the file before it.
        File(app.filesDir, "storage/picked/${song.name}").parentFile!!.mkdirs()
        val bytes = SongFiles.wav(16, 48_000, song.frames) { it * song.seed }
        return storage.put(song.name, bytes).also { tags(it, song) }
    }

    private fun add(song: Song): Track = read(put(song))

    private fun read(address: Uri, modified: Long = 0, size: Long = 0): Track =
        runBlocking { app.importer.import(address, modified, size, direct = true) }

    private fun tags(address: Uri, song: Song) {
        val source = DataSource.toDataSource(app, address)
        ShadowMediaMetadataRetriever.addMetadata(
            source,
            MediaMetadataRetriever.METADATA_KEY_TITLE,
            song.title.orEmpty()
        )
        ShadowMediaMetadataRetriever.addMetadata(
            source,
            MediaMetadataRetriever.METADATA_KEY_ARTIST,
            song.artist
        )
        ShadowMediaMetadataRetriever.addMetadata(
            source,
            MediaMetadataRetriever.METADATA_KEY_ALBUM,
            song.album
        )
    }

    /** A phone without a library and without files. */
    private fun newPhone() {
        app.library.playlists().forEach { app.library.deletePlaylist(it.id) }
        for (table in listOf("plays", "tracks", "local_sources")) {
            app.library.writableDatabase.delete(table, null, null)
        }
        storage.clear()
        ShadowMediaMetadataRetriever.reset()
    }

    private fun backup(): ByteArray = ByteArrayOutputStream().also(BackupManager(app)::write)
        .toByteArray()

    private fun restore(bytes: ByteArray) = BackupManager(app).restore { bytes.inputStream() }

    private fun playlist(): List<Track> =
        app.library.playlistTracks(app.library.playlists().single().id)

    // A restore stores the plays of TIDAL first, so they are compared by their time.
    private fun plays(): List<LibraryStore.PlayEntry> =
        app.library.exportPlays().sortedBy { it.playedAt }

    /** A playlist of [songs] with a song of TIDAL after the first, each played once. */
    private fun library(vararg songs: Song) {
        val files = songs.map(::add)
        val list = app.library.createPlaylist("Mix")
        val all = listOf(files.first(), tidal) + files.drop(1)
        all.forEach { app.library.addToPlaylist(list.id, it) }
        all.forEachIndexed { number, song ->
            app.library.recordPlay(song, 60_000, 1_700_000_000_000 + number)
        }
    }

    // Fixes: Own audio files missing from playlists and history after a restore
    @Test fun aPlaylistKeepsItsOwnSongsAndTheirPlaysOnAnotherPhone() {
        library(Song(), Song("run.wav", 96_000, "Morning Run", seed = 3))
        val bytes = backup()
        newPhone()
        val summary = restore(bytes)
        assertEquals(1, summary.playlists)
        assertEquals(3, summary.plays)
        val restored = playlist()
        assertEquals(
            listOf("Night Walk", "Streamed Song", "Morning Run"),
            restored.map { it.title }
        )
        assertEquals(listOf(null, null, null), restored.map { it.localUri })
        assertEquals(restored.map { it.id }, plays().map { it.track.id })
    }

    private class Case(val name: String, val old: Song, val new: Song, val connects: Boolean)

    private val walk = Song()

    private val cases = listOf(
        Case("the same file", walk, walk, true),
        Case("renamed", walk, walk.copy(name = "other.wav"), true),
        Case("new tags, same name and size", walk, walk.copy(title = "Night walk"), true),
        Case("new tags and another size", walk, walk.copy(title = "Other", frames = 48_100), false),
        Case("another file with the same tags", walk, walk.copy(frames = 48_100), false),
        Case("another file of the name", walk, Song(frames = 96_000, title = "Other"), false),
        Case("renamed without tags", Song(title = null), Song("other.wav", title = null), false),
        Case("the same without tags", Song(title = null), Song(title = null), true)
    )

    private fun checked(case: Case, order: String) {
        val names = "${case.name}, $order"
        val song = playlist().first()
        assertEquals(names, case.connects, song.localUri != null)
        assertEquals(names, 2, playlist().size)
        assertEquals("$names: the plays follow the song", song.id, plays().first().track.id)
    }

    // Fixes the kind (table): Own audio files missing from playlists and history after a restore
    @Test fun aSongFindsItsOwnFileAndNoOtherOne() {
        for (case in cases) {
            newPhone()
            library(case.old)
            val bytes = backup()

            newPhone()
            val _ = restore(bytes)
            val _ = add(case.new)
            checked(case, "the file added after the restore")

            newPhone()
            val _ = add(case.new)
            val _ = restore(bytes)
            checked(case, "the file there at the restore")
        }
    }

    @Test fun aSecondRestoreAddsNothing() {
        library(walk, Song("run.wav", 96_000, "Morning Run"))
        val bytes = backup()
        val rows = { app.library.readableDatabase.compileStatement("SELECT COUNT(*) FROM tracks") }
        val before = rows().simpleQueryForLong() to playlist()
        val _ = restore(bytes)
        assertEquals(
            "On the phone of the backup",
            before,
            rows().simpleQueryForLong() to playlist()
        )
        assertEquals(3, plays().size)

        newPhone()
        val _ = restore(bytes)
        val _ = restore(bytes)
        assertEquals(3, playlist().size)
        assertEquals(3, plays().size)
        val _ = add(walk)
        val _ = restore(bytes)
        assertEquals(listOf(true, false, false), playlist().map { it.localUri != null })
        assertEquals(3, plays().size)
    }

    @Test fun aBackupOfASongThatIsStillMissingFindsItOnTheNextPhone() {
        library(walk)
        val first = backup()
        newPhone()
        val _ = restore(first)
        val second = backup()
        val _ = restore(second)
        assertEquals(2, playlist().size)
        newPhone()
        val _ = restore(second)
        val _ = add(walk)
        assertTrue(playlist().first().localUri != null)
    }

    @Test fun twoFilesThatCannotBeToldApartLeaveTheSongMissing() {
        library(walk)
        val bytes = backup()
        newPhone()
        val _ = add(walk.copy(name = "one.wav"))
        val _ = add(walk.copy(name = "two.wav"))
        val _ = restore(bytes)
        assertEquals(null, playlist().first().localUri)
    }

    @Test fun aSongOfAFileThatStandsAmongThoseOfTidalIsMissing() {
        val text = """{"format":"opentune-backup","version":1,"playlists":[{"title":"Mix",""" +
            """"tracks":[{"id":"local:abc","title":"Old","artist":"Artist"}]}]}"""
        val _ = restore(text.toByteArray())
        assertEquals(listOf(null), playlist().map { it.localUri })
    }

    @Test fun thePlaysOfAFileThatIsInNoPlaylistComeBack() {
        app.library.recordPlay(add(walk), 60_000, 1_700_000_000_000)
        val bytes = backup()
        newPhone()
        assertEquals(1, restore(bytes).plays)
        assertEquals(listOf("Night Walk"), plays().map { it.track.title })
    }

    @Test fun aSongThatVersion085ReadFindsItsFileOnAnotherPhone() {
        // That version kept neither the name nor the size of a file.
        val song = add(walk).copy(fileName = "", fileSize = 0).also(app.library::save)
        app.library.addToPlaylist(app.library.createPlaylist("Mix").id, song)
        val bytes = backup()
        newPhone()
        val _ = restore(bytes)
        // The file stands in another folder, and its title is another one, so that only its name
        // and its size tell it.
        val _ = add(walk.copy(name = "new/walk.wav", title = "Night walk"))
        assertTrue(playlist().single().onDevice)
    }

    @Test fun theSizeOfAFileThatItsProviderDoesNotGiveComesFromItsRecord() {
        val address = put(walk)
        val size = File(app.filesDir, "storage/picked/${walk.name}").length()
        val song = read(address, modified = 1, size = size)
        app.library.save(song.copy(fileName = "", fileSize = 0))
        app.library.addToPlaylist(app.library.createPlaylist("Mix").id, song.copy(fileSize = 0))
        storage.away = true
        val written = JSONObject(String(backup())).getJSONArray("ownSongs").getJSONObject(0)
        assertEquals(size, written.optLong("fileSize"))
    }

    @Test fun aFileThatIsReadAgainTakesNoSongThatWaits() {
        // The backup of another phone names a file of this name and these tags, of another size.
        val longer = walk.copy(frames = 96_000)
        library(longer)
        val bytes = backup()
        newPhone()
        val here = add(walk)
        val _ = restore(bytes)
        // The file of this phone changes, and it now is what the song waits for.
        val _ = read(put(longer), modified = 2)
        assertEquals(null, playlist().first().localUri)
        assertEquals(listOf(here.id), app.library.localTracks().map { it.id })
    }

    @Test fun aSecondRestoreKeepsWhatAConnectedFileSaysNow() {
        library(walk)
        val bytes = backup()
        newPhone()
        val _ = restore(bytes)
        val _ = add(walk)
        // The listener writes new tags, and the song leaves its playlist.
        val _ = read(put(walk.copy(title = "Night Walk, live", frames = 48_100)), modified = 2)
        app.library.deletePlaylist(app.library.playlists().single().id)
        val _ = restore(bytes)
        assertEquals("Night Walk, live", playlist().first().title)
    }

    @Test fun aSignOutKeepsTheHeartOfASongThatWaits() {
        library(walk)
        val bytes = backup()
        newPhone()
        val _ = restore(bytes)
        val waiting = playlist().first()
        app.library.setFavorite(waiting, true)
        app.library.changeListener("another account", another = true)
        assertTrue("after another account", app.library.isFavorite(waiting.id))
        app.library.forgetAccount("another account", emptyList())
        assertTrue("after a sign-out", app.library.isFavorite(waiting.id))
    }

    @Test fun aConnectedFileKeepsTheDateThatItsSongHad() {
        val song = add(walk).copy(addedAt = 1_600_000_000_000).also(app.library::save)
        app.library.addToPlaylist(app.library.createPlaylist("Mix").id, song)
        val bytes = backup()
        newPhone()
        val _ = restore(bytes)
        assertEquals(1_600_000_000_000, add(walk).addedAt)
    }

    @Test fun copiesOfOneFileAreEachGivenToOneOfTheirSongs() {
        val copies = listOf(walk.copy(album = "Night"), Song("copy/walk.wav", album = "Night"))
        library(*copies.toTypedArray())
        val bytes = backup()
        fun connected(moment: String) {
            val files = playlist().filter { it.isFile }
            assertEquals(moment, listOf(true, true), files.map { it.onDevice })
            assertEquals(moment, 2, files.map { it.localUri }.toSet().size)
        }
        // The other phone has the copies in folders of its own.
        val elsewhere = copies.map { it.copy(name = "new/${it.name}") }

        newPhone()
        elsewhere.forEach { val _ = add(it) }
        val _ = restore(bytes)
        connected("the copies there at the restore")

        newPhone()
        val _ = restore(bytes)
        elsewhere.forEach { val _ = add(it) }
        connected("the copies added after the restore")
    }

    @Test fun tenThousandSongsAndAHundredThousandPlaysComeBack() {
        val songs = List(10_000) {
            Track(
                "local:$it",
                "Title $it",
                "Artist",
                durationMs = 1_000L * it,
                localUri = "file:///gone/$it.flac"
            )
        }
        app.library.atomically {
            val list = app.library.createPlaylist("Mix")
            songs.forEach { app.library.addToPlaylist(list.id, it) }
        }
        val plays = List(100_000) {
            LibraryStore.PlayEntry(songs[it % songs.size], 1_000L + it, 5L)
        }
        val _ = app.library.importPlays(plays)
        val bytes = backup()
        newPhone()
        assertEquals(100_000, restore(bytes).plays)
        assertEquals(songs.map { it.title }, playlist().map { it.title })
        assertTrue(playlist().all { it.localUri == null })
    }
}
