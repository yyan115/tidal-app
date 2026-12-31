package io.github.yyan115.opentune.data

import android.database.sqlite.SQLiteDatabase

/**
 * Runs [writes] in one transaction and gives what they return: all of them are stored, or none.
 * Every transaction of the app goes through here.
 *
 * The error of a write is the one that is thrown. SQLite ends a transaction by itself when the
 * storage is full, and the end that is then asked for fails with an error of its own, which would
 * hide that the storage is full.
 */
@IgnorableReturnValue
internal inline fun <T> SQLiteDatabase.inTransaction(
    crossinline writes: SQLiteDatabase.() -> T
): T {
    beginTransaction()
    //noinspection SilentRunCatching: the error of the write is thrown below
    val result = runCatching { writes().also { setTransactionSuccessful() } }
    //noinspection SilentRunCatching: thrown below, or left out for the error of the write
    val end = runCatching { endTransaction() }
    return result.getOrThrow().also { end.getOrThrow() }
}
