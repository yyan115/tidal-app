package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Damage that is found while another thread changes the library. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DamagedLibraryWritersTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val name = "writers.db"
    private val path get() = app.getDatabasePath(name)

    @Before fun remove() {
        path.parentFile?.mkdirs()
        DamagedLibraries.remove(path)
    }

    @After fun clean() = DamagedLibraries.remove(path)

    /** Tags that hold up whoever writes them into the library, in the middle of a change. */
    private class HeldTags : AbstractList<String>() {
        val reached = CountDownLatch(1)
        val letGo = CountDownLatch(1)
        override val size = 1
        override fun get(index: Int): String {
            reached.countDown()
            check(letGo.await(SECONDS, TimeUnit.SECONDS))
            return "tag"
        }
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aChangeOfTheQueueEndsInTheFileThatItBeganIn() {
        val damage = LibraryDamage(path) { _, _ -> }
        val store = LibraryStore(app, name, damage)
        DamagedLibraries.fill(store)
        val queue = DownloadList(store)
        val queued = queue.waiting()
        val tags = HeldTags()
        var failed: Throwable? = null
        // The change that is held up has the lock, so the database is taken before it begins.
        val db = store.writableDatabase
        val writer = thread {
            val songs =
                listOf(
                    Track("held", "Held", "Artist", tags = tags),
                    Track("next", "Next", "Artist")
                )
            failed = runCatching { queue.add(songs.map(::Download)) }.exceptionOrNull()
        }
        assertTrue(tags.reached.await(SECONDS, TimeUnit.SECONDS))
        damage.onCorruption(db)
        val reader = thread { val _ = store.playlists() }
        // The repair closes the database, unless it waits for the change.
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS)
        while (reader.state != Thread.State.BLOCKED && reader.isAlive) {
            assertTrue("The reader neither waits nor ends", System.nanoTime() < end)
            Thread.yield()
        }
        tags.letGo.countDown()
        writer.join()
        reader.join()
        assertEquals(null, failed)
        assertEquals(queued + 2, queue.waiting())
        store.close()
    }

    private companion object {
        const val SECONDS = 20L
    }
}
