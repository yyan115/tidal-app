package io.github.yyan115.opentune

import android.database.sqlite.SQLiteDatabase
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A damaged library costs the listener what is damaged, and nothing else. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DamagedLibraryTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val name = "damaged-test.db"
    private val path get() = app.getDatabasePath(name)

    @After fun remove() = DamagedLibraries.remove(path)

    /** The rows of each table of a new filled library. */
    private fun filled(): Pair<LibraryStore, Map<String, Int>> {
        DamagedLibraries.remove(path)
        val store = LibraryStore(app, name)
        DamagedLibraries.fill(store)
        return store to DamagedLibraries.counts(store)
    }

    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (table): Library deleted without a message when its file is damaged
    @Test fun aDamagedTableCostsOnlyItsOwnRows() {
        // The files of a folder mean nothing without the folder. The songs of a playlist do.
        val costs = mapOf(
            "local_folders" to setOf("local_folders", "folder_tracks"),
            "playlists" to emptySet()
        )
        val tables = filled().second.keys
        assertEquals(13, tables.size)
        for (damaged in tables) {
            val (first, before) = filled()
            assertTrue("A table without rows: $before", before.values.all { it > 0 })
            DamagedLibraries.damage(first, damaged)
            val again = LibraryStore(app, name)
            // The read that meets the damage fails once.
            val _ = runCatching { DamagedLibraries.rows(again, damaged) }
            val after = DamagedLibraries.counts(again)
            again.close()
            val lost = tables.filter { after[it] != before[it] }
            val expected = costs[damaged] ?: setOf(damaged)
            assertEquals("Lost with $damaged damaged", expected, lost.toSet())
            assertEquals(
                "The files beside the library with $damaged",
                listOf("$name.untold"),
                DamagedLibraries.beside(path).map { it.name }
            )
        }
    }

    @Test fun theDamageAndTheRepairAreInTheLog() {
        DamagedLibraries.damage(filled().first, "plays")
        val from = System.currentTimeMillis()
        LibraryStore(app, name).use { again ->
            repeat(2) { val _ = runCatching { again.listeningTotals(0) } }
        }
        val lines = app.debugLog.entries()
            .filter { it.at >= from && it.text.startsWith(Fault.LIBRARY_DAMAGED.text) }
        assertEquals("$lines", 2, lines.size)
        assertTrue("$lines", "not whole: plays" in lines.last().text)
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theRowsBeforeAndAfterADamagedPageComeBack() {
        val (first, before) = filled()
        DamagedLibraries.damagePagesOf(first, listOf(1000))
        val again = LibraryStore(app, name)
        val _ = runCatching { DamagedLibraries.rows(again, "tracks") }
        val ids = again.readableDatabase.rawQuery("SELECT id FROM tracks", null).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        }
        again.close()
        val lost = (1..DamagedLibraries.SONGS).map { DamagedLibraries.song(it).id }
            .filterNot { it in ids }
        assertTrue("Lost: $lost", lost.size in 1..MOST_ON_A_PAGE)
        assertTrue(DamagedLibraries.song(1000).id in lost)
        assertEquals(before.getValue("tracks"), ids.size + lost.size)
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aFileThatCannotBeOpenedIsKeptAsItIs() {
        val first = filled().first
        val file = DamagedLibraries.damageHead(first)
        val damaged = file.readBytes()
        val again = LibraryStore(app, name)
        assertEquals(emptyList<String>(), again.playlists().map { it.title })
        again.close()
        assertTrue(damaged.contentEquals(DamagedLibraries.kept(path).single().readBytes()))
    }

    /** The rows are copied in steps, and every number of them around a step comes over whole. */
    @Test fun librariesOfEverySizeAroundAStepAreCopiedWhole() {
        for (songs in listOf(0, 1, STEP - 1, STEP, STEP + 1, 2 * STEP + 1)) {
            DamagedLibraries.remove(path)
            val first = LibraryStore(app, name)
            first.saveAll((1..songs).map(DamagedLibraries::song))
            first.close()
            DamagedLibraries.waits(path)
            val again = LibraryStore(app, name)
            assertEquals(songs, DamagedLibraries.rows(again, "tracks"))
            again.close()
        }
    }

    /** A newer library is of no harm, and an update of the app reads it again. */
    @Test fun aLibraryOfANewerVersionStaysAsItIs() {
        val (first, _) = filled()
        first.writableDatabase.version = 99
        first.close()
        val again = LibraryStore(app, name)
        val read = runCatching { again.playlists() }
        again.close()
        assertTrue("A newer library was read", read.isFailure)
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READONLY).use {
            assertEquals(99, it.version)
            val songs = it.rawQuery("SELECT COUNT(*) FROM tracks", null).use { rows ->
                rows.moveToFirst()
                rows.getInt(0)
            }
            assertEquals(DamagedLibraries.SONGS, songs)
        }
        assertEquals(0, DamagedLibraries.kept(path).size)
    }

    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (table): Library deleted without a message when its file is damaged
    @Test fun aFileThatWasCutShortGivesBackWhatIsInIt() {
        val (_, before) = filled()
        for (keep in listOf<(Long) -> Long>({ it - 1 }, { it - 2 }, { it * 3 / 4 }, { it / 2 })) {
            DamagedLibraries.remove(path)
            val (store, _) = filled()
            var pages = 0L
            DamagedLibraries.cut(store) { keep(it).also { left -> pages = it - left } }
            val again = LibraryStore(app, name)
            val _ = runCatching { DamagedLibraries.rows(again, "tracks") }
            val after = DamagedLibraries.counts(again)
            again.close()
            val lost = before.keys.sumOf { before.getValue(it) - after.getValue(it) }
            assertTrue("Lost with $pages pages off: $lost", lost <= pages * MOST_ROWS_OF_A_PAGE)
            assertTrue("Nothing came back: $after", after.getValue("tracks") > 0)
        }
    }

    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (table): Library deleted without a message when its file is damaged
    @Test fun theRowsBehindEveryDamagedPageComeBack() {
        val places = listOf(1, 200, 700, 1800, DamagedLibraries.SONGS)
        val many = (600..1200 step 5).toList()
        for (damaged in listOf(places.take(2), places, listOf(1), listOf(places.last()), many)) {
            DamagedLibraries.remove(path)
            val onThePages = DamagedLibraries.damagePagesOf(filled().first, damaged)
            val again = LibraryStore(app, name)
            val _ = runCatching { DamagedLibraries.rows(again, "tracks") }
            val lost = (1..DamagedLibraries.SONGS)
                .filter { again.get(DamagedLibraries.song(it).id) == null }
            again.close()
            assertTrue("Lost $damaged: $lost", lost.containsAll(damaged))
            assertEquals("Lost with $damaged", emptyList<Int>(), lost - onThePages)
        }
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aPlaylistWithoutItsNameKeepsItsSongs() {
        DamagedLibraries.remove(path)
        val first = LibraryStore(app, name)
        val lists = (1..LISTS).map { number ->
            val list = first.createPlaylist("Name $number")
            (number..number + SONGS_OF_A_LIST).forEach {
                first.addToPlaylist(list.id, DamagedLibraries.song(it))
            }
            list.id to first.playlistTracks(list.id).map { it.id }
        }
        DamagedLibraries.damage(first, "playlists")
        val again = LibraryStore(app, name)
        val _ = runCatching { again.playlists() }
        val found = again.playlists()
        assertEquals(
            lists.toMap(),
            found.associate { list ->
                list.id to again.playlistTracks(list.id).map { it.id }
            }
        )
        assertEquals(setOf(app.getString(R.string.type_playlist)), found.map { it.title }.toSet())
        again.close()
    }

    private companion object {
        const val MOST_ON_A_PAGE = 60
        const val MOST_ROWS_OF_A_PAGE = 250
        const val LISTS = 20
        const val SONGS_OF_A_LIST = 30
        const val STEP = 200
    }
}
