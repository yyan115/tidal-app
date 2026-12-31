package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.data.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A library that has no page left ends the run of the downloads at the first song that it cannot
 * save. The songs keep waiting, and the log says why.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class FullLibraryRunTest {
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext<OpenTuneApp>()
    )

    /** The database takes no further page, as on a storage without room. */
    private fun DownloadStage.fillTheLibrary() {
        val database = app.library.writableDatabase
        // No page is left empty that a write could use.
        database.execSQL("VACUUM")
        // The limit holds for the connection that writes, which a transaction has.
        database.beginTransaction()
        try {
            val pages = database.rawQuery("PRAGMA page_count", null).use {
                it.moveToFirst()
                it.getLong(0)
            }
            val limit = database.setMaximumSize(pages * database.pageSize)
            assertEquals(pages * database.pageSize, limit)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    // Fixes: Downloads marked as failed when the library has no room left
    @Test fun aRunWithAFullLibraryKeepsItsSongsAndSaysWhy() {
        DownloadStage(segments = false, picked = false, renames = true).use { stage ->
            // A title so long that the record of its song needs pages of its own.
            val songs = listOf("2600101", "2600102").map {
                stage.song.copy(id = it, title = "Long ".repeat(40_000))
            }
            val _ = stage.app.downloads.list.add(songs.map { Download(it) })
            stage.fillTheLibrary()
            stage.run()
            val waiting = songs.filter { stage.app.downloads.list.waits(it.id) }
            assertEquals(stage.log().toString(), songs.map { it.id }, waiting.map { it.id })
            assertTrue(stage.log().toString(), stage.log().any { "downloads stand still" in it })
        }
    }
}
