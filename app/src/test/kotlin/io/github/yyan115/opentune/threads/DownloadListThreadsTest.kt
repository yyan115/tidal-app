package io.github.yyan115.opentune.threads

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The queue of downloads is changed by the screens, by the service and by the worker. A song that
 * waits keeps its place, a song that failed waits again at its place, and a failed song stays until
 * it is cleared. The queue is a stored table, and SQLite orders the calls itself, so only stress
 * testing runs it, with the database of the test.
 */
@RunWith(LincheckRobolectricRunner::class)
@Config(application = Application::class)
class DownloadListThreadsTest {
    /** What the queue must be: songs in the order of their places, one thread at a time. */
    class Sequential {
        private val rows = LinkedHashMap<Int, Boolean>()

        /** The song that has the reason of a queue that stands still. */
        private var reason: Int? = null
        fun add(n: Int): Int {
            if (rows[n] == false) return 0
            if (reason == n) reason = null
            // The map keeps the place of a song that it holds.
            rows[n] = false
            return 1
        }
        fun remove(n: Int): Boolean = if (rows[n] == false) rows.remove(n) != null else false
        fun fail(n: Int) {
            if (n in rows) rows[n] = true
        }
        fun hold(n: Int) {
            reason = n.takeIf { rows[n] == false }
        }
        fun held() = reason?.let { rows[it] == false } == true
        fun release() {
            reason = null
        }
        fun next(): String? = rows.entries.firstOrNull { !it.value }?.let { "t${it.key}" }
        fun waits(n: Int) = rows[n] == false
        fun waiting() = rows.values.count { !it }
        fun failed() = rows.values.count { it }
        fun rows() = rows.map { "t${it.key}" to it.value }
        fun removeWaiting() {
            rows.values.removeAll { !it }
        }
        fun removeFailed() {
            rows.values.removeAll { it }
        }
    }

    private lateinit var library: LibraryStore

    private fun song(n: Int) = Download(Track("t$n", "Song $n", "Artist"))

    private val calls = listOf(
        Call<DownloadList, Sequential>("add(1)", { it.add(listOf(song(1))) }) { it.add(1) },
        Call("add(2)", { it.add(listOf(song(2))) }) { it.add(2) },
        Call("remove(1)", { it.remove("t1") }) { it.remove(1) },
        Call("remove(2)", { it.remove("t2") }) { it.remove(2) },
        Call("fail(1)", { it.fail("t1", "error") }) { it.fail(1) },
        Call("fail(2)", { it.fail("t2", "error") }) { it.fail(2) },
        Call("hold(1)", { it.hold("t1", "outage") }) { it.hold(1) },
        Call("held()", { it.held() }) { it.held() },
        Call("release()", { it.release() }) { it.release() },
        Call("next()", { it.next()?.track?.id }) { it.next() },
        Call("waits(1)", { it.waits("t1") }) { it.waits(1) },
        Call("waiting()", { it.waiting() }) { it.waiting() },
        Call("failed()", { it.failed() }) { it.failed() },
        Call("rows()", { list -> list.rows(0, 10).map { it.track.id to it.failed } }) { it.rows() },
        Call("removeWaiting()", { it.removeWaiting() }) { it.removeWaiting() },
        Call("removeFailed()", { it.removeFailed() }) { it.removeFailed() }
    )

    @Before fun open() {
        AndroidThreadChecks.assumeEnabled()
        library = LibraryStore(ApplicationProvider.getApplicationContext<Context>(), "threads.db")
    }

    @After fun close() {
        if (::library.isInitialized) library.close()
    }

    private fun create(): DownloadList {
        // Every run starts with an empty queue.
        library.writableDatabase.execSQL("DELETE FROM download_queue")
        return DownloadList(library)
    }

    private fun call(name: String) = calls.first { it.name == name }

    /** Two screens queue the same song at the same moment, and it waits once. */
    private val sameSong = ThreadHistories.Scenario(
        emptyList(),
        List(2) { listOf(call("add(1)"), call("waiting()")) },
        listOf(call("rows()"))
    )

    @Test fun stress() {
        val scenarios = ThreadHistories.scenarios(calls, ThreadHistories.count(SCENARIOS))
        ThreadHistories.check(scenarios + sameSong, INVOCATIONS, ::create, { Sequential() })
    }

    private companion object {
        const val SCENARIOS = 8
        const val INVOCATIONS = 50
    }
}
