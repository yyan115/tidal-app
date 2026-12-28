package io.github.yyan115.opentune

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LIBRARY_VERSION
import io.github.yyan115.opentune.data.LibraryStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opens the database files that the releases of the app made and upgrades them with the code of
 * today. Every file in assets/upgrade holds the same made-up library, see the README there: three
 * songs that were added by hand, from version 4 on two songs of a scanned folder, a playlist with
 * two songs, one saved song and one counted play.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeFromReleasesTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private class Release(val version: Int, val asset: String)

    private val releases: List<Release>
        get() = instrumentation.context.assets.list(FOLDER).orEmpty()
            .mapNotNull { name ->
                FILE.matchEntire(name)?.let { Release(it.groupValues[1].toInt(), name) }
            }
            .sortedBy { it.version }

    @IgnorableReturnValue
    private fun copy(release: Release, name: String): File {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        instrumentation.context.assets.open("$FOLDER/${release.asset}").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return file
    }

    /** Runs [block] on the file of every release, and names the release when one fails. */
    private fun forEachRelease(block: (release: Release, store: LibraryStore) -> Unit) {
        val found = releases
        assertTrue("No database files of releases are found", found.isNotEmpty())
        for (release in found) {
            val name = "upgrade-v${release.version}.db"
            copy(release, name)
            val store = LibraryStore(context, name)
            try {
                block(release, store)
            } catch (error: AssertionError) {
                val which = "The file of database version ${release.version}"
                throw AssertionError("$which: ${error.message}", error)
            } finally {
                store.close()
                context.deleteDatabase(name)
            }
        }
    }

    private fun titles(tracks: List<Track>) = tracks.map { it.title }

    @Test fun theTestAppHoldsTheFileOfEveryVersion() {
        assertEquals((2..LIBRARY_VERSION).toList(), releases.map { it.version })
    }

    @Test fun everyFileUpgradesToTheCurrentVersion() {
        forEachRelease { release, store ->
            assertTrue(release.version <= LIBRARY_VERSION)
            assertEquals(LIBRARY_VERSION, store.readableDatabase.version)
            store.readableDatabase.rawQuery("PRAGMA integrity_check", null).use {
                it.moveToFirst()
                assertEquals("ok", it.getString(0))
            }
            store.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use {
                assertEquals(0, it.count)
            }
        }
    }

    @Test fun theSongsOfEveryReleaseAreStillInTheLibrary() {
        forEachRelease { release, store ->
            val expected = FILE_SONGS + if (release.version >= 4) FOLDER_SONGS else emptyList()
            assertEquals(expected.toSet(), titles(store.localTracks()).toSet())
            assertEquals(expected.size, store.localTracks().size)
            val one = store.localTracks().single { it.title == "Upgrade One" }
            assertEquals("Upgrade Fixtures", one.artist)
            assertEquals("Upgrade Fixtures", one.album)
            assertEquals(60_000L, one.durationMs)
            assertTrue(one.localUri!!.endsWith("upgrade-1.flac"))
            assertEquals(listOf("Upgrade Two"), titles(store.favorites()))
            assertEquals(listOf("Upgrade One"), titles(store.recent()))
        }
    }

    @Test fun noReleaseSaysWhichAccountSignedInButADownloadTellsThatOneDid() {
        forEachRelease { _, store ->
            assertEquals(null, store.listener())
            assertEquals(null, store.onlyAccount())
            assertEquals("A library without TIDAL", false, store.hadAccount())
            val song = Track("230901", "Saved", "Artist")
            store.save(song)
            store.setFavorite(song, true)
            assertEquals("A heart, which a restored backup can get", false, store.hadAccount())
            store.saveDownload(song.copy(localUri = "file:///saved.flac"), "key")
            assertEquals("A download", true, store.hadAccount())
        }
    }

    @Test fun thePlaylistOfEveryReleaseKeepsItsSongsInOrder() {
        forEachRelease { _, store ->
            val playlist = store.playlists().single()
            assertEquals("Upgrade list", playlist.title)
            assertEquals(
                listOf("Upgrade One", "Upgrade Three"),
                titles(store.playlistTracks(playlist.id))
            )
        }
    }

    @Test fun thePlayOfEveryReleaseIsStillCounted() {
        forEachRelease { release, store ->
            val plays = store.exportPlays()
            if (release.version < 3) {
                assertEquals(emptyList<Any>(), plays)
            } else {
                val play = plays.single()
                assertEquals("Upgrade One", play.track.title)
                assertTrue(play.listenedMs in 30_000L..70_000L)
                assertEquals(1, store.listeningTotals(0).first)
            }
        }
    }

    @Test fun theScannedFolderOfEveryReleaseKeepsItsSongs() {
        forEachRelease { release, store ->
            if (release.version < 4) {
                assertEquals(emptyList<Any>(), store.folders())
            } else {
                val folder = store.folders().single()
                assertEquals("UpgradeFolder", folder.name)
                assertEquals(2, folder.trackCount)
                assertEquals(
                    FOLDER_SONGS.toSet(),
                    store.folderTrackIds(folder.id).map { store.get(it)!!.title }.toSet()
                )
            }
        }
    }

    @Test fun everySongKnowsTheFileItCameFrom() {
        forEachRelease { release, store ->
            val tracks = store.localTracks().associateBy { it.title }
            for ((title, key) in SOURCES) {
                val track = tracks[title] ?: continue
                val source = store.sourceFor(key)
                assertTrue("No source for $title", source != null)
                assertEquals(track.id, source!!.trackId)
                assertEquals("Direct flag of $title", title in FILE_SONGS, source.direct)
                // A file that was added before version 5 is read again by the next scan.
                if (release.version < 5) assertEquals(0, source.version)
            }
            assertEquals(tracks.size, SOURCES.count { it.first in tracks })
            assertEquals(
                FILE_SONGS.toSet(),
                tracks.values.filter { store.isDirect(it.id) }.map { it.title }.toSet()
            )
        }
    }

    @Test fun everyRowOfTheOldFileIsStillThere() {
        val found = releases
        assertTrue(found.isNotEmpty())
        for (release in found) {
            val name = "upgrade-rows-v${release.version}.db"
            val (layout, before) = SQLiteDatabase.openDatabase(
                copy(release, "$name-old").path,
                null,
                SQLiteDatabase.OPEN_READWRITE
            ).use { db -> layout(db).let { it to dump(db, it) } }
            copy(release, name)
            val store = LibraryStore(context, name)
            try {
                val after = dump(store.readableDatabase, layout)
                for ((table, rows) in before) {
                    assertEquals(
                        "Rows of $table in the file of database version ${release.version}",
                        rows,
                        after[table]
                    )
                }
            } finally {
                store.close()
                context.deleteDatabase(name)
                context.deleteDatabase("$name-old")
            }
        }
    }

    @Test fun anUpgradedFileHasTheTablesOfANewLibrary() {
        val fresh = "upgrade-fresh.db"
        context.deleteDatabase(fresh)
        val freshStore = LibraryStore(context, fresh)
        try {
            val expected = schemaOf(freshStore.readableDatabase)
            forEachRelease { _, store ->
                assertEquals(expected, schemaOf(store.readableDatabase))
            }
        } finally {
            freshStore.close()
            context.deleteDatabase(fresh)
        }
    }

    @Test fun anUpgradedLibraryTakesNewEntriesAndKeepsThemAfterReopening() {
        val found = releases
        assertTrue(found.isNotEmpty())
        for (release in found) {
            val name = "upgrade-use-v${release.version}.db"
            copy(release, name)
            var store = LibraryStore(context, name)
            try {
                val two = store.localTracks().single { it.title == "Upgrade Two" }
                val playlist = store.playlists().single()
                store.addToPlaylist(playlist.id, two)
                store.recordPlay(two, 40_000L)
                store.setFavorite(two, false)
                store.close()
                store = LibraryStore(context, name)
                val message = "Database version ${release.version}"
                assertEquals(LIBRARY_VERSION, store.readableDatabase.version)
                assertEquals(
                    message,
                    listOf("Upgrade One", "Upgrade Three", "Upgrade Two"),
                    titles(store.playlistTracks(playlist.id))
                )
                assertEquals(message, emptyList<Track>(), store.favorites())
                val plays = store.exportPlays()
                assertEquals(message, if (release.version < 3) 1 else 2, plays.size)
                assertEquals(message, "Upgrade Two", plays.last().track.title)
            } finally {
                store.close()
                context.deleteDatabase(name)
            }
        }
    }

    private fun tables(db: SQLiteDatabase): List<String> = db.rawQuery(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT IN " +
            "('android_metadata','sqlite_sequence') ORDER BY name",
        null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun columns(db: SQLiteDatabase, table: String): List<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }

    /** The columns of every table. */
    private fun layout(db: SQLiteDatabase): Map<String, List<String>> =
        tables(db).associateWith { columns(db, it) }

    /** The rows of every table of the [layout], as text. */
    private fun dump(db: SQLiteDatabase, layout: Map<String, List<String>>) =
        layout.mapValues { (table, columns) -> rows(db, table, columns) }

    private fun rows(db: SQLiteDatabase, table: String, columns: List<String>): List<String> {
        val list = columns.joinToString(",")
        val order = columns.indices.joinToString(",") { (it + 1).toString() }
        return db.rawQuery("SELECT $list FROM $table ORDER BY $order", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(columns.indices.joinToString("|") { cursor.text(it) })
                }
            }
        }
    }

    private fun Cursor.text(column: Int): String = if (isNull(column)) "null" else getString(column)

    /** The tables, columns, indexes and foreign keys of a database, in a form to compare. */
    private fun schemaOf(db: SQLiteDatabase): Map<String, Set<String>> =
        tables(db).associateWith { table ->
            buildSet {
                db.rawQuery("PRAGMA table_info($table)", null).use {
                    while (it.moveToNext()) {
                        add(
                            "column ${it.getString(1)} ${it.getString(2)} " +
                                "notnull=${it.getInt(3)} default=${it.text(4)} key=${it.getInt(5)}"
                        )
                    }
                }
                db.rawQuery("PRAGMA index_list($table)", null).use {
                    while (it.moveToNext()) add("index ${it.getString(1)} unique=${it.getInt(2)}")
                }
                db.rawQuery("PRAGMA foreign_key_list($table)", null).use {
                    while (it.moveToNext()) {
                        val target = "${it.getString(2)}.${it.getString(4)}"
                        add("foreign key ${it.getString(3)} to $target")
                    }
                }
            }
        }

    private companion object {
        const val FOLDER = "upgrade"
        val FILE = Regex("""library-v(\d+)\.db""")
        val FILE_SONGS = listOf("Upgrade One", "Upgrade Two", "Upgrade Three")
        val FOLDER_SONGS = listOf("Folder One", "Folder Two")
        const val PROVIDER = "com.android.externalstorage.documents"
        val SOURCES = listOf(
            "Upgrade One" to "$PROVIDER|primary:Music/UpgradeFixtures/upgrade-1.flac",
            "Upgrade Two" to "$PROVIDER|primary:Music/UpgradeFixtures/upgrade-2.flac",
            "Upgrade Three" to "$PROVIDER|primary:Music/UpgradeFixtures/upgrade-3.flac",
            "Folder One" to "$PROVIDER|primary:Music/UpgradeFolder/folder-1.flac",
            "Folder Two" to "$PROVIDER|primary:Music/UpgradeFolder/folder-2.flac"
        )
    }
}
