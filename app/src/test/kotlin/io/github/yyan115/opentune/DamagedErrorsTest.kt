package io.github.yyan115.opentune

import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOutOfMemoryException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import android.database.sqlite.SQLiteTableLockedException
import io.github.yyan115.opentune.data.isDamage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Only damage costs a row. A file that cannot be read now waits. */
@RunWith(RobolectricTestRunner::class)
class DamagedErrorsTest {
    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (table): Library deleted without a message when its file is damaged
    @Test fun onlyDamageCountsAsDamage() {
        val damage = listOf(
            SQLiteDatabaseCorruptException(),
            SQLiteBlobTooBigException(),
            SQLiteException("no such table: tracks")
        )
        val later = listOf(
            SQLiteFullException(),
            SQLiteDiskIOException(),
            SQLiteDatabaseLockedException(),
            SQLiteTableLockedException(),
            SQLiteOutOfMemoryException(),
            SQLiteCantOpenDatabaseException(),
            SQLiteAccessPermException(),
            SQLiteReadOnlyDatabaseException()
        )
        val named = { error: SQLiteException -> error.javaClass.simpleName }
        assertEquals(emptyList<String>(), damage.filterNot(::isDamage).map(named))
        assertEquals(emptyList<String>(), later.filter(::isDamage).map(named))
    }
}
