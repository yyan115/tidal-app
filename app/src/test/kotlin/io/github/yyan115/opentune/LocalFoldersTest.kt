package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LocalFolder
import io.github.yyan115.opentune.data.LocalImporter
import io.github.yyan115.opentune.data.LocalSource
import io.github.yyan115.opentune.data.ScanState
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What the library keeps about the files of a music folder and about the files that the listener
 * added by hand, when the library cannot be written and when a file cannot be read.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LocalFoldersTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val storage = FakeStorage.install(app)
    private val song = SongFiles.wav(16, 48_000, 4_800) { it }
    private val noSong = ByteArray(4_000) { (it * 31).toByte() }
    private lateinit var folder: LocalFolder

    @Before fun addTheFolder() {
        folder = app.library.addFolder(storage.tree.toString(), "Music")
    }

    /** Scans the folder and gives the state that the scan leaves, which is none when it worked. */
    private fun scan(): ScanState? = runBlocking {
        storage.opened.clear()
        app.folders.rescan(folder)
        withTimeout(30_000) {
            app.folders.scans.first { it[folder.id]?.running != true }
        }[folder.id]
    }

    private fun songs() = app.library.folderTrackIds(folder.id)
        .mapNotNull { app.library.get(it)?.title }.sorted()

    private fun source(file: Uri) = app.library.sourceFor(DocumentKey.of(file.toString()))

    /** The record of [file] as an older version of the app left it. */
    private fun makeOld(file: Uri) = source(file)!!.copy(version = LocalImporter.VERSION - 1)
        .also(app.library::recordSource)

    /** Every write of a song and of its record fails during [action], as with a full storage. */
    private fun whileFull(action: () -> Unit) {
        val database = app.library.writableDatabase
        val tables = listOf("tracks", "local_sources")
        tables.forEach {
            database.execSQL(
                "CREATE TRIGGER full_$it BEFORE INSERT ON $it " +
                    "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
            )
        }
        action()
        tables.forEach { database.execSQL("DROP TRIGGER full_$it") }
    }

    @Test fun aFolderThatIsAwayDoesNotHaveEveryOtherFolderScannedAtEachStart() {
        val _ = storage.put("Here.wav", SongFiles.wav(16, 48_000, 480) { it })
        val _ = scan()
        // A folder on a card that is away, whose file an older version read.
        val away = app.library.addFolder("content://nowhere.documents/tree/card", "Card")
        val song = Track("local:away", "Away", "Artist", localUri = "file:///card/Away.wav")
        app.library.save(song)
        app.library.addToFolder(away.id, song.id)
        app.library.recordSource(
            LocalSource(
                "nowhere.documents|card/Away.wav",
                song.id,
                1,
                1,
                LocalImporter.VERSION - 1,
                false
            )
        )
        fun scannedAt() = app.library.folders().single { it.id == folder.id }.scannedAt
        val before = scannedAt()
        Thread.sleep(5)
        app.folders.rescanStale()
        assertTrue("The scans end", AppThreads.awaitFree(30_000))
        assertEquals("A folder that was just scanned", before, scannedAt())
    }

    @Test fun aFileThatWasAddedByHandIsReadAgainOnceTheLibraryCanBeWritten() {
        val file = storage.put("By hand.wav", song)
        val _ = runBlocking { app.importer.import(file, direct = true) }
        val old = makeOld(file)
        // An error here has no handler in the app and would end it.
        whileFull { runBlocking { app.folders.refreshFiles() } }
        assertEquals("The record stays as it was", old, source(file))
        runBlocking { app.folders.refreshFiles() }
        assertEquals(LocalImporter.VERSION, source(file)?.version)
    }

    @Test fun aScanGoesOnWhenTheLibraryCannotBeWrittenAndTheNextOneReadsTheFilesAgain() {
        val file = storage.put("Old.wav", song)
        assertNull(scan())
        val old = makeOld(file)
        val new = storage.put("New.wav", song)
        whileFull { assertNull("The folder can be read", scan()) }
        assertEquals("The song that was there stays", listOf("Old"), songs())
        assertEquals(old, source(file))
        assertNull("The new file is not on record without its song", source(new))
        assertNull(scan())
        assertEquals(listOf("New", "Old"), songs())
        assertEquals(LocalImporter.VERSION, source(file)?.version)
    }

    @Test fun aFileThatThePlayerCannotReadIsOpenedAgainOnlyAfterItChanged() {
        val _ = storage.put("Song.wav", song)
        val broken = storage.put("Broken.mka", noSong)
        assertNull(scan())
        assertEquals(setOf("Broken.mka", "Song.wav"), storage.opened.toSet())
        assertNull(scan())
        assertEquals("Files that a second scan opens", emptyList<String>(), storage.opened)
        val _ = storage.put("Broken.mka", noSong.copyOf(3_000))
        assertNull(scan())
        assertEquals(setOf("Broken.mka"), storage.opened.toSet())
        assertEquals(listOf("Song"), songs())
        val _ = storage.put("Broken.mka", song)
        assertNull(scan())
        assertEquals("The file holds a song now", listOf("Broken", "Song"), songs())
        assertEquals(LocalImporter.idFor(DocumentKey.of("$broken")), source(broken)?.trackId)
    }

    @Test fun aFileThatCouldNotBeOpenedIsReadAtTheNextScan() {
        val file = storage.put("Song.wav", song)
        val faults = listOf(
            FileNotFoundException("The card is away"),
            SecurityException("The access was withdrawn")
        )
        for (fault in faults) {
            storage.refusal = fault
            assertNull(scan())
            assertNull("The fault can pass, so nothing is on record: $fault", source(file))
        }
        storage.refusal = null
        assertNull(scan())
        assertEquals(listOf("Song"), songs())
    }

    /** What a repair of a damaged library leaves: the places and the record of a lost song. */
    @Test fun aScanReadsAgainTheFilesWhoseSongsAreGoneFromTheLibrary() {
        val _ = storage.put("First.wav", song)
        val _ = storage.put("Second.wav", SongFiles.wav(16, 48_000, 9_600) { it })
        assertNull(scan())
        val ids = app.library.folderTrackIds(folder.id).sortedBy { app.library.get(it)?.title }
        val mix = app.library.createPlaylist("Mix")
        ids.forEach { app.library.addToPlaylist(mix.id, app.library.get(it)!!) }
        val database = app.library.writableDatabase
        val lost: (String) -> Unit = { database.delete("tracks", "id=?", arrayOf(it)) }
        val unreadable: (String) -> Unit = {
            database.execSQL("UPDATE tracks SET payload='{' WHERE id=?", arrayOf(it))
        }
        val cases = listOf(
            "one row lost" to { lost(ids[0]) },
            "every row lost" to { ids.forEach(lost) },
            "one row unreadable" to { unreadable(ids[1]) }
        )
        for ((case, harm) in cases) {
            harm()
            assertNull(case, scan())
            val there = app.library.playlistTracks(mix.id).map { it.title }
            assertEquals(case, listOf("First", "Second"), there)
        }
    }

    @Test fun aDownloadWhoseSongIsGoneFromTheLibraryIsListedAsAFile() {
        val file = storage.put("Loaded.wav", song)
        val download = Track("7", "Loaded", "Artist", localUri = "$file")
        app.library.saveDownload(download, DocumentKey.of("$file"))
        app.library.writableDatabase.delete("tracks", "id=?", arrayOf(download.id))
        assertNull(scan())
        assertEquals(listOf("Loaded"), songs())
    }

    @Test fun aRemovedFolderTakesTheRecordsOfItsUnreadableFilesWithIt() {
        val broken = storage.put("Broken.mka", noSong)
        assertNull(scan())
        assertEquals(LocalImporter.VERSION, source(broken)?.version)
        app.folders.remove(folder.id)
        assertNull(source(broken))
    }
}
