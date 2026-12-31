package io.github.yyan115.opentune

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.LibraryWaits
import io.github.yyan115.opentune.data.REPAIR_PATIENCE_MS
import io.github.yyan115.opentune.data.REPAIR_PAUSE_MS
import io.github.yyan115.opentune.data.RepairStorage
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Each state of a damaged library, and each step from one to the next. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DamagedLibraryStepsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val name = "steps.db"
    private val path get() = app.getDatabasePath(name)
    private val storage = FailingStorage()

    @Before fun remove() {
        path.parentFile?.mkdirs()
        DamagedLibraries.remove(path)
    }

    @After fun clean() = DamagedLibraries.remove(path)

    /** The library as a start of the app finds it. */
    private fun started() = LibraryStore(app, name, LibraryDamage(path, storage) { _, _ -> })

    private fun filled() = started().also(DamagedLibraries::fill)

    private fun counts(store: LibraryStore) = DamagedLibraries.counts(store)

    /** A filled library that waits for its repair, and the number of the rows of each table. */
    private fun waiting(): Map<String, Int> {
        DamagedLibraries.remove(path)
        val store = filled()
        val rows = counts(store)
        store.close()
        DamagedLibraries.waits(path)
        return rows
    }

    private fun refused(store: LibraryStore) {
        val _ = assertThrows(LibraryWaits::class.java) { val _ = store.playlists() }
    }

    /** A library whose last songs and playlist are only in the journal, as both files. */
    private fun withAJournal(): Pair<ByteArray, ByteArray> {
        val store = filled()
        // The pages of the old file and of the new one are not the same after this.
        store.writableDatabase.execSQL("DELETE FROM tracks WHERE rowid<1000")
        val _ = store.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)
            .use { it.moveToFirst() }
        val _ = store.createPlaylist("Only in the journal")
        store.saveAll((1..100).map { DamagedLibraries.song(DamagedLibraries.SONGS + it) })
        val files = path.readBytes() to journal.readBytes()
        store.close()
        val _ = File(path.path + "-shm").delete()
        return files
    }

    private val journal get() = File(path.path + "-wal")

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun whatIsOnlyInTheJournalComesBack() {
        val (main, changes) = withAJournal()
        path.writeBytes(main)
        journal.writeBytes(changes)
        DamagedLibraries.waits(path)
        started().use { store ->
            assertEquals(
                listOf("Damaged library", "Only in the journal"),
                store.playlists().map { it.title }
            )
        }
    }

    /** SQLite writes the changes of a journal into any file that it finds beside it. */
    @Test fun theOldJournalDoesNotReachTheNewFile() {
        val (_, changes) = withAJournal()
        val whole = path.readBytes()
        DamagedLibraries.waits(path)
        val rows = started().use(::counts)
        path.writeBytes(whole)
        DamagedLibraries.waits(path)
        val leaves = object : RepairStorage() {
            override fun delete(file: File): Boolean {
                if (file == path) journal.writeBytes(changes)
                return super.delete(file)
            }
        }
        LibraryStore(app, name, LibraryDamage(path, leaves) { _, _ -> }).use { store ->
            assertEquals(rows, counts(store))
            store.readableDatabase.rawQuery("PRAGMA integrity_check", null).use {
                it.moveToFirst()
                assertEquals("ok", it.getString(0))
            }
        }
    }

    /** What the listener would change in a library that waits could be lost or come back. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun nobodyReadsOrChangesALibraryThatWaits() {
        val rows = waiting()
        storage.room = 0
        val store = started()
        refused(store)
        val _ = assertThrows(LibraryWaits::class.java) { val _ = store.createPlaylist("New") }
        val _ = assertThrows(LibraryWaits::class.java) { store.clearHistory() }
        assertTrue(store.waits)
        assertTrue("The listener is not told", store.damaged)
        storage.room = null
        storage.time += REPAIR_PAUSE_MS
        val seen = store.changes.value
        assertEquals(rows, counts(store))
        assertFalse(store.waits)
        assertTrue("The screens do not read the library again", store.changes.value > seen)
        // Every row is there, so there is nothing to tell any more.
        assertFalse(store.damaged)
        store.close()
        assertEquals(emptyList<File>(), DamagedLibraries.beside(path))
    }

    /** Android takes nothing back that an app wrote when it ends it. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun whatAnEndedRepairLeftTakesNoRoomFromTheNextOne() {
        val rows = waiting()
        val free = path.length() + LEFT_BYTES
        File(path.path + ".repaired").writeBytes(ByteArray(LEFT_BYTES))
        storage.room = free
        assertEquals(rows, started().use(::counts))
    }

    /** The next start knows of the damage before a read meets it. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theNextStartFindsTheLibraryWaiting() {
        DamagedLibraries.damage(filled(), "plays")
        storage.room = 0
        started().use { store ->
            val _ = runCatching { store.listeningTotals(0) }
            refused(store)
        }
        started().use(::refused)
        storage.room = null
        started().use { assertEquals(1, it.playlists().size) }
    }

    /** The storage can fill up at any page of the copy, and stay full for many starts. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aCopyThatMetAFullStorageIsMadeAgain() {
        for (pages in listOf(5, 30, 60, 100)) {
            val rows = waiting()
            storage.pages = pages
            repeat(3) {
                started().use { store ->
                    refused(store)
                    storage.time += REPAIR_PATIENCE_MS
                    refused(store)
                }
            }
            storage.pages = 0
            // A full storage is no error of the file, so the first one of the file still waits.
            storage.refuses = { "FROM plays " in it }
            started().use { store ->
                refused(store)
                storage.time += REPAIR_PATIENCE_MS
                refused(store)
            }
            storage.refuses = { false }
            started().use { assertEquals("After $pages pages", rows, counts(it)) }
        }
    }

    /** The room that is needed is that of the file and one megabyte. */
    @Test fun aFullPhoneIsNotReadAsAFileThatCannotBeRead() {
        val rows = waiting()
        storage.room = path.length() + (1 shl 20) - 1
        // Without room Android cannot open the file, at any number of starts.
        storage.refuses = { true }
        repeat(2) {
            started().use { store ->
                repeat(2) {
                    refused(store)
                    storage.time += REPAIR_PATIENCE_MS
                }
            }
        }
        storage.refuses = { false }
        started().use(::refused)
        storage.room = path.length() + (1 shl 20)
        started().use { assertEquals(rows, counts(it)) }
    }

    /** A repair that failed costs time, so the next use does not try it again at once. */
    @Test fun theNextTryWaitsTenSeconds() {
        val _ = waiting()
        assertEquals(10_000, REPAIR_PAUSE_MS)
        assertEquals(60_000, REPAIR_PATIENCE_MS)
        storage.room = 0
        val store = started()
        refused(store)
        storage.room = null
        storage.time += REPAIR_PAUSE_MS - 1
        refused(store)
        storage.time += 1
        assertEquals(1, store.playlists().size)
        store.close()
    }

    /** An error that passes can be over at the next try or at a later start. */
    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (table): Library deleted without a message when its file is damaged
    @Test fun aReadErrorThatPassesCostsNothing() {
        for (table in listOf("sqlite_master", "tracks", "playlist_tracks", "plays")) {
            for (lasts in listOf(1L, REPAIR_PAUSE_MS + 1, REPAIR_PATIENCE_MS - 1)) {
                for (starts in 1..3) {
                    val rows = waiting()
                    val end = storage.time + lasts
                    storage.refuses = { "FROM $table " in it && storage.time < end }
                    repeat(starts - 1) { started().use(::refused) }
                    val store = started()
                    while (storage.time < end) {
                        refused(store)
                        storage.time += REPAIR_PAUSE_MS
                    }
                    assertEquals("$lasts ms at $table, $starts starts", rows, counts(store))
                    store.close()
                }
            }
        }
    }

    /** An error that stays costs what it closes, and not the use of the library for good. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aReadErrorThatStaysCostsItsRowsAtTheNextStart() {
        val rows = waiting()
        storage.refuses = { "FROM plays " in it }
        val first = started()
        repeat(2) {
            refused(first)
            storage.time += 2 * REPAIR_PATIENCE_MS
        }
        first.close()
        val next = started()
        refused(next)
        storage.time += REPAIR_PATIENCE_MS - 1
        refused(next)
        storage.time += REPAIR_PAUSE_MS
        assertEquals(rows + ("plays" to 0), counts(next))
        assertTrue(next.damaged)
        next.close()
        // The rows are in the file, and nobody could look at them.
        assertEquals(1, DamagedLibraries.kept(path).size)
    }

    /** The file waits in its place, so a second damage finds it there. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun damageWhileTheLibraryWaitsCostsOnlyWhatItMeets() {
        val rows = waiting()
        storage.room = 0
        val store = started()
        refused(store)
        store.close()
        DamagedLibraries.damageClosed(path, "plays")
        DamagedLibraries.damageClosed(path, "repeat_releases")
        storage.room = null
        val next = started()
        assertEquals(rows + mapOf("plays" to 0, "repeat_releases" to 0), counts(next))
        DamagedLibraries.damage(next, "download_queue")
        val _ = runCatching { DamagedLibraries.rows(next, "download_queue") }
        assertEquals(
            rows + mapOf("plays" to 0, "repeat_releases" to 0, "download_queue" to 0),
            counts(next)
        )
        next.close()
    }

    /** Android refuses to read a row of more than two megabytes. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aRowTooLargeForAndroidCostsOnlyItself() {
        val first = filled()
        val rows = counts(first)
        first.cache("1", "large", "x".repeat(3_000_000))
        first.cache("1", "behind", "[]")
        first.close()
        DamagedLibraries.waits(path)
        val again = started()
        assertEquals(rows + ("cloud_cache" to rows.getValue("cloud_cache") + 1), counts(again))
        assertEquals("[]", again.cache("1", "behind"))
        again.close()
    }

    /**
     * Ends the app before each step of the repair of the library that [damaged] leaves, and then
     * lets [next] look at it. It gives the number of the steps.
     */
    private fun endAtEveryStep(damaged: () -> Unit, next: (step: Int) -> Unit): Int {
        for (step in 0..MOST_STEPS) {
            damaged()
            storage.steps = 0
            storage.endsAt = step
            val ended = runCatching { started().use { val _ = it.playlists() } }
            storage.endsAt = -1
            next(step)
            if (ended.isSuccess) return step
            assertTrue("Step $step: $ended", ended.exceptionOrNull() is AppEnded)
        }
        throw AssertionError("The repair does not end")
    }

    /** The end of the app at any step costs nothing, and nothing comes over twice. */
    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (table): Library deleted without a message when its file is damaged
    @Test fun theAppCanEndAtEveryStepOfTheRepair() {
        var rows = emptyMap<String, Int>()
        val steps = endAtEveryStep({ rows = waiting() }) { step ->
            started().use { assertEquals("After the end at step $step", rows, counts(it)) }
            assertEquals("Step $step", emptyList<File>(), DamagedLibraries.beside(path))
        }
        assertTrue("Only $steps steps", steps > DamagedLibraries.SONGS / STEP)
    }

    /** A file that gave nothing is kept, also when the app ends while it is put aside. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theAppCanEndWhileAFileThatGaveNothingIsPutAside() {
        var content = byteArrayOf()
        val _ = endAtEveryStep({
            DamagedLibraries.remove(path)
            content = DamagedLibraries.damageHead(filled()).readBytes()
        }) { step ->
            started().use { assertEquals(emptyList<String>(), it.playlists().map { it.title }) }
            val kept = DamagedLibraries.kept(path).single()
            assertTrue("Step $step", content.contentEquals(kept.readBytes()))
        }
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theNextStartStillTellsOfTheDamage() {
        DamagedLibraries.damage(filled(), "plays")
        val again = started()
        val _ = runCatching { again.listeningTotals(0) }
        assertEquals(1, again.playlists().size)
        assertTrue(again.damaged)
        again.close()
        val next = started()
        assertTrue("Nothing to tell at the next start", next.damaged)
        next.damageTold()
        next.close()
        assertFalse(started().damaged)
    }

    /** Damage that cost no row is no reason to say that some may be missing. */
    @Test fun damageThatCostsNothingIsNotTold() {
        DamagedLibraries.damage(filled(), "plays_time")
        val again = started()
        val _ = runCatching { again.playedSince(0) }
        assertEquals(DamagedLibraries.SONGS, DamagedLibraries.rows(again, "tracks"))
        assertFalse(again.damaged)
        again.close()
        assertEquals(emptyList<File>(), DamagedLibraries.beside(path))
    }

    /** The lists show the songs in the order of their rows. */
    @Test fun theOrderOfTheRowsIsKept() {
        val first = started()
        first.saveAll(listOf(3, 1, 2, 5, 4).map(DamagedLibraries::song))
        first.writableDatabase.execSQL("DELETE FROM tracks WHERE id='damaged-2'")
        listOf(5, 3, 4).forEach { first.setFavorite(DamagedLibraries.song(it), true) }
        val order = first.favorites().map { it.id }
        first.close()
        DamagedLibraries.waits(path)
        val again = started()
        assertEquals(order, again.favorites().map { it.id })
        again.close()
    }

    /** A change that runs when the damage is met ends in the file that it began in. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aChangeThatRunsIsNotCutByTheRepair() {
        val damage = LibraryDamage(path, storage) { _, _ -> }
        val store = LibraryStore(app, name, damage)
        val list = store.createPlaylist("Before")
        store.atomically {
            damage.onCorruption(store.writableDatabase)
            store.renamePlaylist(list.id, "In the change")
            assertTrue("The file was replaced inside a change", store.waits)
        }
        assertEquals(listOf("In the change"), store.playlists().map { it.title })
        assertFalse(store.waits)
        store.close()
    }

    /** A read that began on the old file can report its damage when the new one is in use. */
    @Test fun aLateReportOfTheOldFileCostsNothing() {
        val rows = waiting()
        val damage = LibraryDamage(path, storage) { _, _ -> }
        val store = LibraryStore(app, name, damage)
        val old = store.writableDatabase
        store.close()
        damage.onCorruption(old)
        assertEquals(rows, counts(store))
        assertFalse(store.damaged)
        store.close()
    }

    /** A song of a list that the listener deleted does not bring the list back. */
    @Test fun aSongWithoutItsListMakesNoListWhenNoNameIsLost() {
        val first = filled()
        first.close()
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            val place = ContentValues()
            place.put("playlist_id", "deleted")
            place.put("track_id", DamagedLibraries.song(1).id)
            place.put("position", 1)
            val _ = it.insertOrThrow("playlist_tracks", null, place)
        }
        DamagedLibraries.waits(path)
        val again = started()
        assertEquals(listOf("Damaged library"), again.playlists().map { it.title })
        again.close()
    }

    /** Numbers of rows with wide gaps, as after many songs that left the library. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aDamagedPageBeforeAWideGapInTheNumbersIsPassed() {
        val first = filled()
        first.writableDatabase.execSQL(
            "UPDATE tracks SET rowid=rowid+1000000000000 WHERE rowid>1000"
        )
        DamagedLibraries.damagePagesOf(first, listOf(1000))
        val again = started()
        val _ = runCatching { DamagedLibraries.rows(again, "tracks") }
        val kept = DamagedLibraries.rows(again, "tracks")
        val behind = again.get(DamagedLibraries.song(1900).id)
        again.close()
        assertTrue("Kept $kept", kept >= DamagedLibraries.SONGS - MOST_ON_A_PAGE)
        assertEquals("Damaged song 1900", behind?.title)
    }

    /** Each of them was a whole library, so a later one takes the place of none. */
    @Test fun everyFileThatGaveNothingIsKept() {
        var store = filled()
        val contents = mutableListOf<ByteArray>()
        repeat(TIMES) {
            contents += DamagedLibraries.damageHead(store).readBytes()
            store = started()
            val _ = store.createPlaylist("Round $it")
        }
        store.close()
        val kept = DamagedLibraries.kept(path)
        assertEquals(TIMES, kept.size)
        kept.forEachIndexed { at, file ->
            assertTrue("File $at", contents[at].contentEquals(file.readBytes()))
        }
    }

    private companion object {
        const val STEP = 200
        const val MOST_STEPS = 100
        const val MOST_ON_A_PAGE = 60
        const val TIMES = 4
        const val LEFT_BYTES = 4 * 1024 * 1024
    }
}
