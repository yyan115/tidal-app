package io.github.yyan115.opentune

import android.database.sqlite.SQLiteDatabase
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.LocalSource
import java.io.File
import java.io.RandomAccessFile

private const val PAGE = 4096
private const val HEAD = 100

private fun overwrite(file: File, at: Int, length: Int = PAGE) = RandomAccessFile(file, "rw").use {
    it.seek(at.toLong())
    it.write(ByteArray(length) { 0x5a })
}

/** Closes [store] and gives its file with every row in it. No change waits beside it then. */
@UnstableApi
private fun closed(store: LibraryStore): File {
    val db = store.writableDatabase
    check(db.pageSize == PAGE.toLong())
    db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
    val file = File(db.path.orEmpty())
    store.close()
    return file
}

/** Libraries with something in every table, and the damage that a fault of the storage leaves. */
@UnstableApi
internal object DamagedLibraries {
    const val SONGS = 2000

    fun song(number: Int) = Track("damaged-$number", "Damaged song $number", "Artist")

    /** Puts rows into every table of [store]. */
    fun fill(store: LibraryStore) {
        store.saveAll((1..SONGS).map(::song))
        val list = store.createPlaylist("Damaged library")
        store.addToPlaylist(list.id, song(1))
        store.addToPlaylist(list.id, song(SONGS))
        store.cache("1", "albums", "[]")
        store.queueFavorite("1", song(1).id, true)
        store.atomically { repeat(PLAYS) { store.recordPlay(song(1), 5, 1000L + it) } }
        store.queueScrobble(1, "{}")
        val folder = store.addFolder("content://music", "Music")
        store.addToFolder(folder.id, song(1).id)
        store.recordSource(LocalSource("music|1", song(1).id, 1, 1, 1, false))
        store.allowAgain(song(1).id)
        store.recordDownloadFile("music|2", song(2).id)
        val _ = DownloadList(store).add(listOf(Download(song(3))))
    }

    private const val PLAYS = 500

    /** The number of the rows of each table, each of which is read. */
    fun counts(store: LibraryStore): Map<String, Int> = store.readableDatabase.rawQuery(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
            "AND name<>'android_metadata' ORDER BY rowid",
        null
    ).use { tables ->
        buildMap {
            while (tables.moveToNext()) tables.getString(0).let { put(it, rows(store, it)) }
        }
    }

    fun rows(store: LibraryStore, table: String): Int =
        store.readableDatabase.rawQuery("SELECT * FROM $table", null).use { rows ->
            var count = 0
            while (rows.moveToNext()) count++
            count
        }

    /** Overwrites the first page of [table] with nonsense, and closes [store]. */
    fun damage(store: LibraryStore, table: String) = damageClosed(closed(store), table)

    /** Overwrites the first page of [table] in [file], a closed library. */
    fun damageClosed(file: File, table: String) {
        val root = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, { })
            .use { database ->
                database.rawQuery("SELECT rootpage FROM sqlite_master WHERE name=?", arrayOf(table))
                    // The first page holds the list of the tables.
                    .use { if (it.moveToFirst()) it.getInt(0) else 1 }
            }
        overwrite(file, (root - 1) * PAGE)
    }

    /**
     * Overwrites the page of each of the [songs], and closes [store]. It gives the numbers of all
     * songs that stand on these pages.
     */
    @IgnorableReturnValue
    fun damagePagesOf(store: LibraryStore, songs: Iterable<Int>): Set<Int> {
        val file = closed(store)
        val content = String(file.readBytes(), Charsets.ISO_8859_1)
        return songs.map { number ->
            val at = content.lastIndexOf("\"Damaged song $number\"")
            require(at >= 0) { "Song $number" }
            at / PAGE * PAGE
        }.toSet().flatMapTo(HashSet()) { page ->
            overwrite(file, page)
            Regex("\"Damaged song (\\d+)\"").findAll(content.substring(page, page + PAGE))
                .map { it.groupValues[1].toInt() }
        }
    }

    /** Overwrites the start of the file, without which it cannot be opened, and closes [store]. */
    @IgnorableReturnValue
    fun damageHead(store: LibraryStore): File = closed(store).also { overwrite(it, 0, HEAD) }

    /** Cuts the end off the file of [store], as a write that did not come to its end leaves it. */
    fun cut(store: LibraryStore, keep: (pages: Long) -> Long) =
        RandomAccessFile(closed(store), "rw").use { it.setLength(keep(it.length() / PAGE) * PAGE) }

    /** The damaged files beside [database] that nothing came out of. */
    fun kept(database: File): List<File> = beside(database)
        .filter { it.name.matches(Regex("""\Q${database.name}\E\.damaged-\d+""")) }

    /** Every file beside [database] that the repair makes. */
    fun beside(database: File): List<File> = database.parentFile?.listFiles().orEmpty()
        .filter { it.name.startsWith(database.name + ".") }.sortedBy { it.name }

    /** Marks the closed [database] as damaged. Every row of it can be read. */
    fun waits(database: File) = check(File(database.path + ".waits").createNewFile())

    fun remove(database: File) {
        database.parentFile?.listFiles().orEmpty()
            .filter { it.name.startsWith(database.name) }
            .forEach { val _ = it.delete() }
    }
}
