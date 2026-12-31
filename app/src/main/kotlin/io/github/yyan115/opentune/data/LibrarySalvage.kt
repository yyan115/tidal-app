package io.github.yyan115.opentune.data

import android.content.ContentValues
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOutOfMemoryException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import android.database.sqlite.SQLiteTableLockedException
import java.io.File

/** The rows that are read in one request while no damage is in the way. */
private const val SALVAGE_STEP = 200

/**
 * How fast the stride over a damaged place grows: each look goes this part of the way that is
 * behind it further. The rows right behind a damaged page are found one by one.
 */
private const val STRIDE_SHARE = 64

/** No damage is this many rows long, so from here on each look goes twice as far as the last. */
private const val FAR = 1_000_000L

private const val ROW = "salvaged_row"

private const val TABLES = "SELECT name FROM sqlite_master WHERE type='table' " +
    "AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata' ORDER BY rowid"

/**
 * Whether [error] says that the file is damaged. The other errors say that it cannot be read now,
 * such as with no memory or on a fault of the storage, which can pass.
 */
internal fun isDamage(error: SQLiteException) = when (error) {
    is SQLiteDiskIOException,
    is SQLiteDatabaseLockedException,
    is SQLiteTableLockedException,
    is SQLiteOutOfMemoryException,
    is SQLiteCantOpenDatabaseException,
    is SQLiteFullException,
    is SQLiteAccessPermException,
    is SQLiteReadOnlyDatabaseException -> false

    else -> true
}

/** The damaged library is of a newer version of the app, which this one cannot copy. */
internal class NewerLibrary : SQLiteException("A newer version of the app wrote the library")

/** The damaged library cannot be read now, and [cause] is no damage. */
internal class UnreadNow(cause: Exception) : SQLiteException("Not readable now", cause)

/**
 * What came out of a damaged library: the number of its [rows], the tables with rows that are
 * [missing], and whether another error than damage [refused] some of them.
 */
internal class Salvaged(
    private val rows: Int,
    private val missing: List<String>,
    private val refused: Boolean
) {
    val whole get() = missing.isEmpty()

    /** Whether the file can hold something that this app was not able to look at. */
    val unread get() = !whole && (rows == 0 || refused)

    override fun toString() = "$rows rows copied, " +
        if (whole) "every table whole" else "not whole: ${missing.joinToString()}"
}

/**
 * Copies what can be read of a damaged library into [into], a new one. Each table is read from its
 * first row on, and behind a damaged place from the next row that can be read. With [last], a row
 * that cannot be read for another reason than damage is passed over too. Without it such an error
 * ends the copy with [UnreadNow].
 */
internal class LibrarySalvage(
    private val storage: RepairStorage,
    private val into: SQLiteDatabase,
    private val playlistName: String,
    private val last: Boolean
) {
    private var rows = 0
    private val missing = mutableListOf<String>()
    private var refused = false

    /** Copies the rows of [file] in one change. */
    fun copy(file: File): Salvaged {
        into.inTransaction {
            // The tables stand in the order in which they were made, so a row comes after the row
            // that it belongs to.
            val tables = rawQuery(TABLES, null).use(::texts)
            val from = attempt { open(file) }
            if (from == null) {
                missing += tables
            } else {
                from.library.use { old ->
                    // A newer version of the app knows what its file holds. It stays for that one.
                    if ((attempt { old.version } ?: 0) > into.version) throw NewerLibrary()
                    for (table in tables.filter { it in from.tables }) {
                        if (!Table(old, table).copy()) missing += table
                    }
                }
            }
        }
        return Salvaged(rows, missing, refused)
    }

    /** The damaged library with its tables. */
    private class Old(val library: SQLiteDatabase, val tables: List<String>)

    private fun open(file: File): Old {
        val from = SQLiteDatabase.openDatabase(
            file.path,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            // The default of Android would delete the file.
            DatabaseErrorHandler { }
        )
        try {
            return Old(from, storage.read(from, TABLES).use(::texts))
        } catch (error: SQLiteException) {
            from.close()
            throw error
        }
    }

    private fun texts(rows: Cursor) = buildList { while (rows.moveToNext()) add(rows.getString(0)) }

    /** What [read] gives, or null when damage is in the way. */
    private fun <T> attempt(read: () -> T): T? = try {
        read()
    } catch (error: SQLiteException) {
        //noinspection SilentCatch: thrown on, or the table is given back as not whole
        if (!isDamage(error)) {
            if (!last) throw UnreadNow(error)
            refused = true
        }
        null
    } catch (error: IllegalStateException) {
        //noinspection SilentCatch: a row too big for Android is passed over, as damage is
        null
    }

    private inner class Table(private val from: SQLiteDatabase, private val name: String) {
        private val columns = into.rawQuery("PRAGMA table_info($name)", null).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(1)) }
        }

        /** Reads the rows upwards, and says whether all of them came over. */
        fun copy(): Boolean {
            var whole = true
            var next = Long.MIN_VALUE
            var step = SALVAGE_STEP
            // Every round reads on, shortens the step or jumps forwards, so the walk ends.
            while (next < Long.MAX_VALUE) {
                val read = read(next, step)
                if (read != null) {
                    for ((_, row) in read) if (!add(row)) whole = false
                    next = read.lastOrNull()?.let { (number, _) -> number + 1 } ?: Long.MAX_VALUE
                    step = SALVAGE_STEP
                } else if (step > 1) {
                    step = 1
                } else {
                    whole = false
                    next = behind(next)
                }
            }
            return whole
        }

        /** Puts [row] into the new library, and says whether it found its place. */
        private fun add(row: ContentValues): Boolean = try {
            insert(name, row)
        } catch (error: SQLiteConstraintException) {
            //noinspection SilentCatch: a row whose list was lost has no place to go
            // The songs of a playlist are worth more than its name.
            if (name == "playlist_tracks" && "playlists" in missing) {
                val list = ContentValues()
                list.put("id", row.getAsString("playlist_id"))
                list.put("title", playlistName)
                insert("playlists", list) && insert(name, row)
            } else {
                false
            }
        }

        private fun insert(table: String, row: ContentValues): Boolean {
            val number = into.insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_IGNORE)
            if (number >= 0) rows++
            return number >= 0
        }

        /**
         * The first number behind the damage at [number] from which a read works. Without one it is
         * the last number of all.
         */
        private fun behind(number: Long): Long {
            val start = number.coerceAtLeast(0)
            var failed = start
            var distance = 1L
            while (failed < Long.MAX_VALUE) {
                val next = if (distance >= Long.MAX_VALUE - start) {
                    Long.MAX_VALUE
                } else {
                    start + distance
                }
                if (read(next, 1) != null) return firstBetween(failed, next)
                failed = next
                val stride =
                    if (distance > FAR) distance else (distance / STRIDE_SHARE).coerceAtLeast(1)
                distance = distance.coerceAtMost(Long.MAX_VALUE - stride) + stride
            }
            return Long.MAX_VALUE
        }

        /** The first number after [failed] from which a read works, which [works] is one of. */
        private fun firstBetween(failed: Long, works: Long): Long {
            var low = failed
            var high = works
            while (high - low > 1) {
                val middle = low + (high - low) / 2
                if (read(middle, 1) != null) high = middle else low = middle
            }
            return high
        }

        /**
         * The next rows from [number] on, each with its number, or null when damage stops the read.
         * SQLite looks for the number itself, because a look for what comes after a number goes to
         * the page of that number, which can be the damaged one. A damaged page can give a number
         * that does not come after the one before, and the walk would then not end.
         */
        private fun read(number: Long, step: Int): List<Pair<Long, ContentValues>>? = attempt {
            storage.read(
                from,
                "SELECT rowid AS $ROW, * FROM $name WHERE rowid>=? ORDER BY rowid LIMIT $step",
                "$number"
            ).use { rows ->
                var last: Long? = null
                var ordered = true
                buildList {
                    while (ordered && rows.moveToNext()) {
                        val found = rows.getLong(0)
                        ordered = found >= number && (last == null || found > last)
                        last = found
                        if (ordered) add(found to values(rows))
                    }
                }.takeIf { ordered }
            }
        }

        private fun values(row: Cursor): ContentValues {
            val values = ContentValues()
            for (index in 1 until row.columnCount) {
                val column = row.getColumnName(index)
                // A newer library can hold more than this one knows.
                if (column !in columns) continue
                when (row.getType(index)) {
                    Cursor.FIELD_TYPE_NULL -> values.putNull(column)
                    Cursor.FIELD_TYPE_INTEGER -> values.put(column, row.getLong(index))
                    Cursor.FIELD_TYPE_FLOAT -> values.put(column, row.getDouble(index))
                    Cursor.FIELD_TYPE_BLOB -> values.put(column, row.getBlob(index))
                    else -> values.put(column, row.getString(index))
                }
            }
            return values
        }
    }
}
