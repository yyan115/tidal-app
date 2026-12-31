package io.github.yyan115.opentune

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import io.github.yyan115.opentune.data.RepairStorage
import java.io.File

/** The app is over. Nothing of the app catches this, as nothing outlives the end of a process. */
internal class AppEnded : Error()

/** A storage for the repair of a damaged library that fails when a test says so. */
internal class FailingStorage : RepairStorage() {
    /** The bytes that are free without an unfinished copy, or null for those of the machine. */
    var room: Long? = null

    /** The pages that the new library can have, or 0 for no limit. */
    var pages = 0

    /** The time since the start of the phone. */
    var time = 0L

    /** Whether a read with this query fails, although nothing is damaged. */
    var refuses: (String) -> Boolean = { false }

    /** When reads failed for that reason since the app started. */
    val refused = mutableListOf<Long>()

    /** The step of a repair that the app does not live to see, or -1. */
    var endsAt = -1
    var steps = 0

    /** What the end of the app is. */
    var ends: () -> Unit = { throw AppEnded() }

    private fun step() {
        if (steps++ == endsAt) ends()
    }

    /** As on a phone, an unfinished copy takes its part of the free room. */
    override fun room(file: File): Long =
        room?.let { it - File(file.path + ".repaired").length() } ?: super.room(file)

    override fun now(): Long = time

    override fun create(file: File): SQLiteDatabase {
        step()
        val database = super.create(file)
        if (pages > 0) {
            database.rawQuery("PRAGMA max_page_count=$pages", null).use { it.moveToFirst() }
        }
        return database
    }

    override fun read(from: SQLiteDatabase, query: String, vararg values: String): Cursor {
        step()
        if (refuses(query)) {
            refused += time
            throw SQLiteDiskIOException("disk I/O error")
        }
        return super.read(from, query, *values)
    }

    override fun move(from: File, to: File): Boolean {
        step()
        return super.move(from, to)
    }

    override fun delete(file: File): Boolean {
        step()
        return super.delete(file)
    }
}
