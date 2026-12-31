package io.github.yyan115.opentune

import android.database.sqlite.SQLiteDatabase
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.LIBRARY_VERSION
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.LibraryWaits
import io.github.yyan115.opentune.data.REPAIR_PATIENCE_MS
import io.github.yyan115.opentune.data.RepairStorage
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a damaged library keeps of the old file, and what its copy takes over. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DamagedKeptFileTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val name = "kept.db"
    private val path get() = app.getDatabasePath(name)
    private val journal get() = File(path.path + "-wal")
    private val storage = FailingStorage()

    @Before fun remove() {
        path.parentFile?.mkdirs()
        DamagedLibraries.remove(path)
    }

    @After fun clean() = DamagedLibraries.remove(path)

    private fun started() = LibraryStore(app, name, LibraryDamage(path, storage) { _, _ -> })

    private fun filled() = started().also(DamagedLibraries::fill)

    private fun rows(file: File, query: String) =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(query, null).use {
                buildList { while (it.moveToNext()) add(it.getString(0)) }
            }
        }

    /** A library that waits, whose last playlist is only in the journal, on a failing storage. */
    private fun unreadableWithAJournal() {
        DamagedLibraries.remove(path)
        storage.refuses = { false }
        val store = filled()
        store.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)
            .use { it.moveToFirst() }
        store.writableDatabase.rawQuery("PRAGMA wal_autocheckpoint=0", null)
            .use { it.moveToFirst() }
        val _ = store.createPlaylist(ONLY_IN_THE_JOURNAL)
        val file = path.readBytes()
        val changes = journal.readBytes()
        store.close()
        path.writeBytes(file)
        journal.writeBytes(changes)
        val _ = File(path.path + "-shm").delete()
        DamagedLibraries.waits(path)
        storage.refuses = { true }
    }

    /** Two starts of the app that meet the error, the second one for long enough to give up. */
    private fun giveUp() {
        repeat(2) { start ->
            val store = started()
            val read = runCatching { store.playlists() }
            // The end of the app is what the caller waits for.
            (read.exceptionOrNull() as? AppEnded)?.let { throw it }
            if (start == 1 && read.exceptionOrNull() is LibraryWaits) {
                storage.time += REPAIR_PATIENCE_MS
                val _ = store.playlists()
            }
            store.close()
        }
    }

    private fun keptPlaylists() = DamagedLibraries.kept(path)
        .flatMap { rows(it, "SELECT title FROM playlists") }

    @Test fun aFileThatIsKeptHasTheChangesOfItsJournal() {
        unreadableWithAJournal()
        giveUp()
        assertTrue("Kept: ${keptPlaylists()}", ONLY_IN_THE_JOURNAL in keptPlaylists())
    }

    @Test fun theJournalStaysWithItsFileWheneverTheAppEnds() {
        var step = 0
        do {
            unreadableWithAJournal()
            storage.steps = 0
            storage.endsAt = step
            val ended = runCatching { giveUp() }.exceptionOrNull() is AppEnded
            storage.endsAt = -1
            if (ended) giveUp()
            assertTrue(
                "End at step $step: ${keptPlaylists()}",
                ONLY_IN_THE_JOURNAL in keptPlaylists()
            )
            assertTrue(++step < MOST_STEPS)
        } while (ended)
    }

    /** The error can be over when the app starts again, and the library is read whole then. */
    @Test fun theJournalIsReadWhenTheErrorPassesAfterAnEnd() {
        var step = 0
        do {
            unreadableWithAJournal()
            storage.steps = 0
            storage.endsAt = step
            val ended = runCatching { giveUp() }.exceptionOrNull() is AppEnded
            storage.endsAt = -1
            storage.refuses = { false }
            val found = started().use { again -> again.playlists().map { it.title } } +
                keptPlaylists()
            assertTrue("End at step $step: $found", ONLY_IN_THE_JOURNAL in found)
            assertTrue(++step < MOST_STEPS)
        } while (ended)
    }

    /**
     * The app can end while a sign-out removes the kept files. Changes that outlive their file look
     * like those of the library that waits next, and bring the old playlists into it.
     */
    @Test fun aJournalGoesBeforeItsFile() {
        // The folder lists its files in an order of its own, so both came first once.
        val files = (1..KEPT).flatMap { number ->
            listOf("$name.damaged-$number", "$name.damaged-$number-wal")
                .let { if (number % 2 == 0) it else it.reversed() }
        }
        files.forEach { File(path.parentFile, it).writeText("old") }
        val gone = mutableListOf<String>()
        val order = object : RepairStorage() {
            override fun delete(file: File): Boolean = super.delete(file).also { gone += file.name }
        }
        LibraryDamage(path, order) { _, _ -> }.forgetKept()
        assertEquals(files.toSet(), gone.toSet())
        val late = files.filter { "$it-wal" in gone && gone.indexOf("$it-wal") > gone.indexOf(it) }
        assertEquals("Gone before their journals", emptyList<String>(), late)
    }

    /** A newer version of the app knows what its file holds, and this one does not copy it. */
    @Test fun aDamagedLibraryOfANewerVersionWaitsForThatVersion() {
        val store = filled()
        store.writableDatabase.execSQL("ALTER TABLE playlists ADD COLUMN colour TEXT")
        store.writableDatabase.version = LIBRARY_VERSION + 1
        store.close()
        DamagedLibraries.waits(path)
        val again = started()
        val _ = assertThrows(LibraryWaits::class.java) { val _ = again.playlists() }
        again.close()
        assertEquals(emptyList<File>(), DamagedLibraries.kept(path))
        assertEquals(listOf("${LIBRARY_VERSION + 1}"), rows(path, "PRAGMA user_version"))
        assertEquals(
            listOf("Damaged library"),
            rows(path, "SELECT title FROM playlists WHERE colour IS NULL")
        )
        assertTrue(File(path.path + ".waits").exists())
    }

    /** A column that an earlier build added has no place in the new file, and its rows have. */
    @Test fun aColumnThatThisVersionDoesNotKnowCostsNoRow() {
        val store = filled()
        store.writableDatabase.execSQL("ALTER TABLE playlists ADD COLUMN colour TEXT")
        store.writableDatabase.execSQL("UPDATE playlists SET colour='red'")
        val rows = DamagedLibraries.counts(store)
        store.close()
        DamagedLibraries.waits(path)
        assertEquals(rows, started().use(DamagedLibraries::counts))
    }

    @Test fun aRowThatFindsNoPlaceIsToldToTheListener() {
        val store = filled()
        store.writableDatabase.execSQL("PRAGMA foreign_keys=OFF")
        store.writableDatabase.execSQL("INSERT INTO folder_tracks VALUES ('gone','gone')")
        store.close()
        DamagedLibraries.waits(path)
        started().use { again ->
            val _ = again.playlists()
            assertTrue("The listener is not told", again.damaged)
        }
    }

    @Test fun theRoomForARepairCountsTheJournal() {
        unreadableWithAJournal()
        storage.refuses = { false }
        val spare = 1L shl 20
        storage.room = path.length() + spare
        val _ = assertThrows(LibraryWaits::class.java) { val _ = started().playlists() }
        storage.room = path.length() + journal.length() + spare
        assertTrue(started().use { it.playlists() }.any { it.title == ONLY_IN_THE_JOURNAL })
    }

    @Test fun damageThatIsFoundTellsTheScreens() {
        DamagedLibraries.damage(filled(), "plays")
        storage.room = 0
        started().use { again ->
            val seen = again.changes.value
            val _ = runCatching { DamagedLibraries.rows(again, "plays") }
            assertTrue("The screens do not read the library again", again.changes.value > seen)
        }
    }

    private companion object {
        const val ONLY_IN_THE_JOURNAL = "Only in the journal"
        const val MOST_STEPS = 80
        const val KEPT = 6
    }
}
