package io.github.yyan115.opentune

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.LocalImporter
import io.github.yyan115.opentune.data.absorb
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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

    // Fixes: Saved own audio files missing after a restore
    @Test fun aSavedFileStaysSavedOnAnotherPhone() {
        val names = listOf("Night Walk", "Morning Run")
        app.library.setFavorite(add(walk), true)
        app.library.setFavorite(add(Song("run.wav", 96_000, "Morning Run")), true)
        val before = app.library.favorites().map { it.title }
        assertEquals(names.reversed(), before)
        val bytes = backup()
        newPhone()
        val _ = restore(bytes)
        assertEquals(before, app.library.favorites().map { it.title })
        val _ = add(walk)
        val saved = app.library.favorites().associate { it.title to it.onDevice }
        assertEquals(mapOf("Night Walk" to true, "Morning Run" to false), saved)
    }

    // Fixes the kind (table): Saved own audio files missing after a restore
    @Test fun aFileComesBackInEveryListThatKeptIt() {
        val lists = listOf<Triple<String, (Track) -> Unit, () -> List<Track>>>(
            Triple(
                "saved",
                { app.library.setFavorite(it, true) },
                { app.library.favorites() }
            ),
            Triple(
                "a playlist",
                { app.library.addToPlaylist(app.library.createPlaylist("Mix").id, it) },
                { playlist() }
            ),
            Triple(
                "the history",
                { app.library.recordPlay(it, 60_000, 1_700_000_000_000) },
                { plays().map { it.track } }
            )
        )
        for ((name, keep, read) in lists) {
            newPhone()
            keep(add(walk))
            val bytes = backup()
            newPhone()
            val _ = restore(bytes)
            val _ = add(walk)
            assertEquals(name, listOf(true), read().map { it.onDevice })
        }
    }

    /** A playlist with [title] that holds [song], which was played once at [at]. */
    private fun listed(title: String, song: Track, at: Long) {
        app.library.addToPlaylist(app.library.createPlaylist(title).id, song)
        app.library.recordPlay(song, 60_000, at)
    }

    private fun onDevice() = app.library.playlists()
        .map { list -> app.library.playlistTracks(list.id).map { it.onDevice } }

    private val copies get() = listOf(
        walk.copy(album = "Night"),
        Song("copy/walk.wav", album = "Night")
    )

    @Test fun twoListsWithCopiesOfOneFileBothGetTheCopyThatIsThere() {
        val files = copies.map(::add)
        listed("A", files[0], 1_700_000_000_000)
        listed("B", files[1], 1_700_000_000_001)
        val bytes = backup()
        newPhone()
        val _ = add(copies[0])
        val _ = restore(bytes)
        assertEquals(listOf(listOf(true), listOf(true)), onDevice())
    }

    @Test fun aRestoreAddsNoSongForAFileThatWasJoinedWithItsCopy() {
        val files = copies.map(::add)
        listed("A", files[0], 1_700_000_000_000)
        listed("B", files[1], 1_700_000_000_001)
        val bytes = backup()
        // A scan found the second file gone, and its copy took its places and plays.
        app.library.atomically { app.library.absorb(mapOf(files[1].id to files[0].id)) }
        val _ = restore(bytes)
        assertEquals(listOf(listOf(true), listOf(true)), onDevice())
        assertEquals(2, plays().size)
    }

    @Test fun aFileThatABetterCopyReplacedStaysTheSongOfTheBackup() {
        library(walk)
        val bytes = backup()
        val _ = read(put(walk.copy(frames = 48_100)), modified = 2)
        val _ = restore(bytes)
        assertEquals(listOf(true, false), playlist().map { it.onDevice })
        assertEquals(2, plays().size)
    }

    @Test fun aSongOfTwoBackupsFindsItsFileInBoth() {
        val file = walk.copy(album = "Night")
        val backups = listOf("phone", "tablet").map { device ->
            newPhone()
            listed(device, add(file.copy(name = "$device/walk.wav")), 1_700_000_000_000)
            backup()
        }
        newPhone()
        backups.forEach { val _ = restore(it) }
        val _ = add(file)
        assertEquals(listOf(listOf(true), listOf(true)), onDevice())
        val _ = restore(backups[1])
        assertEquals(listOf(listOf(true), listOf(true)), onDevice())
    }

    @Test fun thePlaysOfAFileThatLeftTheLibraryAreNotCountedTwice() {
        library(walk)
        val listened = app.library.listeningTotals(0)
        val bytes = backup()
        app.library.removeLocal(playlist().first().id)
        val _ = restore(bytes)
        assertEquals(listened, app.library.listeningTotals(0))
        val _ = add(walk)
        assertEquals(listened, app.library.listeningTotals(0))
    }

    /** An importer that runs [then] after it has asked which songs wait for a file. */
    private fun importer(then: () -> Unit) = LocalImporter(app, app.library) { size ->
        app.library.missingSongs(size).also { then() }
    }

    private fun reading(importer: LocalImporter, address: Uri) = thread {
        val _ = runBlocking { importer.import(address, direct = true) }
    }

    /**
     * An importer at which each of two readings waits for the other one. Where one comes after the
     * other, the first one waits in vain and goes on.
     */
    private fun meetingImporter(): LocalImporter {
        val both = CountDownLatch(2)
        return importer {
            both.countDown()
            val _ = both.await(2, TimeUnit.SECONDS)
        }
    }

    /** A phone that restored a playlist with one own song and has no file yet. */
    private fun restoredWithoutFiles() {
        library(walk)
        val bytes = backup()
        newPhone()
        val _ = restore(bytes)
    }

    @Test fun twoFilesReadAtOnceDoNotTakeOneSong() {
        restoredWithoutFiles()
        val importer = meetingImporter()
        val files = listOf("one.wav", "two.wav").map { put(walk.copy(name = it)) }
        files.map { reading(importer, it) }.forEach(Thread::join)
        assertEquals(2, app.library.localTracks().size)
    }

    @Test fun oneFileReadTwiceAtOnceStaysOneSong() {
        restoredWithoutFiles()
        val importer = meetingImporter()
        val file = put(walk)
        List(2) { reading(importer, file) }.forEach(Thread::join)
        assertEquals(listOf(playlist().first().id), app.library.localTracks().map { it.id })
    }

    @Test fun aFileThatIsStoredWhileABackupIsRestoredIsFoundByIt() {
        library(walk)
        val bytes = backup()
        newPhone()
        val asked = CountDownLatch(1)
        val restored = CountDownLatch(1)
        val importer = importer {
            asked.countDown()
            val _ = restored.await(2, TimeUnit.SECONDS)
        }
        val file = reading(importer, put(walk))
        assertTrue(asked.await(30, TimeUnit.SECONDS))
        val restoring = thread {
            val _ = restore(bytes)
            restored.countDown()
        }
        file.join()
        restoring.join()
        assertTrue(playlist().first().onDevice)
    }

    @Test fun aSongThatARestoreBringsAfterAFileWasReadIsFoundByTheNextFile() {
        library(walk)
        val bytes = backup()
        newPhone()
        // The library has looked for the songs that wait before the restore brings one.
        val _ = add(Song("run.wav", 96_000, "Morning Run"))
        val _ = restore(bytes)
        val _ = add(walk)
        assertTrue(playlist().first().onDevice)
    }

    /** Songs of a restored backup that wait, each for a file of another size. */
    private fun waiting(count: Int) = app.library.saveAll(
        List(count) { Track("local:missing:$it", "Song $it", "Artist", fileSize = 1_000L + it) }
    )

    /** The time in which a hundred new files look for their songs. */
    private fun hundredLookups(): Long {
        // The first one reads the songs that wait.
        val _ = app.library.missingSongs(1_000)
        val start = System.nanoTime()
        for (place in 0L until 100) assertEquals(1, app.library.missingSongs(1_000 + place).size)
        return System.nanoTime() - start
    }

    @Test fun aNewFileFindsItsSongAsFastWhileTenThousandSongsWait() {
        waiting(100)
        val few = hundredLookups()
        waiting(10_000)
        val many = hundredLookups()
        // Ten times over the time for a hundred songs, and a tenth of a second for the machine.
        assertTrue("$many ns, and $few ns with 100 songs", many < few * 10 + 100_000_000)
    }

    @Test fun thousandsOfSongsAndTheirPlaysComeBack() {
        val songs = List(3_000) {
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
            songs.forEach {
                app.library.save(it)
                app.library.addToPlaylist(list.id, it)
            }
        }
        val plays = List(30_000) {
            LibraryStore.PlayEntry(songs[it % songs.size], 1_000L + it, 5L)
        }
        val _ = app.library.importPlays(plays)
        val bytes = backup()
        newPhone()
        assertEquals(30_000, restore(bytes).plays)
        assertEquals(songs.map { it.title }, playlist().map { it.title })
        assertTrue(playlist().all { it.localUri == null })
    }
}
