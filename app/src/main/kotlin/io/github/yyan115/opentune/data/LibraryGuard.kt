package io.github.yyan115.opentune.data

import android.database.sqlite.SQLiteException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * A read or a write of the library can fail, such as on a fault of the storage, and no such failure
 * may close the app. Every scope of the app carries this. A failure of the library that no code
 * caught ends the work that asked for it and is written to the debug log, and [told] can tell the
 * listener that what they asked for did not happen. Any other failure goes on to Android, which
 * closes the app.
 */
fun libraryGuard(log: () -> DebugLog, told: () -> Unit = {}): CoroutineContext =
    CoroutineExceptionHandler { _, error ->
        if (error is SQLiteException) {
            log().fault(Fault.LIBRARY_UNREADABLE, "work of the app", error)
            told()
        } else {
            val thread = Thread.currentThread()
            thread.uncaughtExceptionHandler?.uncaughtException(thread, error)
        }
    }
