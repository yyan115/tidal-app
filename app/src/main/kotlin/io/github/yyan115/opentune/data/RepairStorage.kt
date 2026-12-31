package io.github.yyan115.opentune.data

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import java.io.File

/**
 * What the repair of a damaged library asks of the phone. A test puts a storage in its place that
 * is full, that fails or that ends the app at any step.
 */
internal open class RepairStorage {
    /** The bytes that are free beside [file]. */
    open fun room(file: File): Long = file.absoluteFile.parentFile?.usableSpace ?: 0

    /** The time since the start of the phone, which no change of the clock moves. */
    open fun now(): Long = SystemClock.elapsedRealtime()

    /**
     * A new database in [file]. A copy that does not come to its end is thrown away, so its journal
     * needs no file.
     */
    open fun create(file: File): SQLiteDatabase = SQLiteDatabase.openDatabase(
        file,
        SQLiteDatabase.OpenParams.Builder()
            .addOpenFlags(SQLiteDatabase.CREATE_IF_NECESSARY)
            .setJournalMode("MEMORY")
            .build()
    )

    open fun read(from: SQLiteDatabase, query: String, vararg values: String): Cursor =
        from.rawQuery(query, values)

    open fun move(from: File, to: File): Boolean = from.renameTo(to)

    open fun delete(file: File): Boolean = file.delete()
}
