package io.github.yyan115.opentune

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The stored queue of downloads keeps its order, holds each song once, and gives any part of itself
 * without reading the rest.
 */
@RunWith(AndroidJUnit4::class)
class DownloadListTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "download-list-test.db"
    private lateinit var store: LibraryStore
    private val list by lazy { DownloadList(store) }

    @Before fun open() {
        context.deleteDatabase(name)
        store = LibraryStore(context, name)
    }

    @After fun close() {
        store.close()
        context.deleteDatabase(name)
    }

    private fun song(index: Int) = Track(
        "s$index",
        "Song $index",
        "Artist",
        "Album",
        durationMs = 200_000,
        explicit = index % 2 == 0,
        addedAt = 1_700_000_000_000L + index
    )
    private fun songs(range: IntRange) = range.map { Download(song(it)) }
    private fun ids() = list.rows(0, 100_000).map { it.track.id }

    @Test fun theDownloadsKeepTheOrderInWhichTheyWereQueued() {
        val _ = list.add(songs(1..700))
        val _ = list.add(songs(701..703))
        assertEquals((1..703).map { "s$it" }, ids())
        assertEquals("s1", list.next()?.track?.id)
        assertEquals("The song comes back as it went in", song(1), list.next()?.track)
    }

    @Test fun aSongThatWaitsIsNotQueuedAgainAndKeepsItsPlace() {
        assertEquals(3, list.add(songs(1..3)))
        val before = list.changes.value
        assertEquals("The same songs again", 0, list.add(songs(1..3)))
        assertEquals(
            "Nothing changed, so no screen reads the queue again",
            before,
            list.changes.value
        )
        assertEquals(2, list.add(songs(2..5)))
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), ids())
    }

    @Test fun aFailedDownloadKeepsItsPlaceWhileItIsPassedOverAndWhenItIsTriedAgain() {
        val _ = list.add(songs(1..3))
        list.fail("s1", "interrupted")
        assertEquals(listOf("s1", "s2", "s3"), ids())
        assertEquals(
            Download(song(1), failed = true, error = "interrupted"),
            list.rows(0, 1).single()
        )
        assertEquals("s2", list.next()?.track?.id)
        assertFalse(list.waits("s1"))
        assertEquals(2 to 1, list.waiting() to list.failed())
        assertEquals(1, list.add(songs(1..1)))
        assertEquals(listOf("s1", "s2", "s3"), ids())
        assertEquals(3 to 0, list.waiting() to list.failed())
        assertNull("The reason of the earlier try is gone", list.rows(0, 1).single().error)
        assertEquals("It is the next one", "s1", list.next()?.track?.id)
    }

    @Test fun removingTakesOutWhatWaitsAndLeavesWhatFailed() {
        val _ = list.add(songs(1..4))
        list.fail("s2", "save")
        assertTrue(list.remove("s3"))
        assertFalse("It is gone already", list.remove("s3"))
        assertFalse("A failed download is cleared and not cancelled", list.remove("s2"))
        list.removeWaiting()
        assertEquals(listOf("s2"), ids())
        assertNull(list.next())
        list.removeFailed()
        assertEquals(emptyList<String>(), ids())
    }

    @Test fun anyPartOfTheQueueIsReadByItsPlace() {
        val _ = list.add(songs(1..1_200))
        assertEquals((501..550).map { "s$it" }, list.rows(500, 50).map { it.track.id })
        assertEquals(
            "The end of the queue",
            (1_191..1_200).map { "s$it" },
            list.rows(1_190, 50).map { it.track.id }
        )
        assertEquals(emptyList<Download>(), list.rows(1_200, 50))
    }

    @Test fun theQueueIsThereAfterTheAppWasClosed() {
        val _ = list.add(songs(1..3))
        list.fail("s3", "folder")
        store.close()
        store = LibraryStore(context, name)
        val again = DownloadList(store)
        assertEquals(listOf("s1", "s2", "s3"), again.rows(0, 10).map { it.track.id })
        assertEquals("folder", again.rows(2, 1).single().error)
    }

    @Test fun theLibraryOfAnEarlierVersionGetsTheQueue() {
        val old = "download-list-upgrade-test.db"
        context.deleteDatabase(old)
        val file = context.getDatabasePath(old).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "CREATE TABLE tracks (id TEXT PRIMARY KEY, payload TEXT NOT NULL, favorite INTEGER NOT NULL DEFAULT 0, played INTEGER NOT NULL DEFAULT 0)"
            )
            db.version = 7
        }
        val upgraded = LibraryStore(context, old)
        try {
            assertEquals(2, DownloadList(upgraded).add(songs(1..2)))
        } finally {
            upgraded.close()
            context.deleteDatabase(old)
        }
    }
}
