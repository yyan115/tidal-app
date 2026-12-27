package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Generated
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadList
import io.github.yyan115.opentune.data.LibraryStore
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Whatever a listener and the downloads do to the stored queue, and in whatever order, it holds
 * what a simple list would hold.
 */
@RunWith(AndroidJUnit4::class)
class DownloadListRulesTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "download-rules-test.db"
    private lateinit var store: LibraryStore

    @Before fun open() {
        context.deleteDatabase(name)
        store = LibraryStore(context, name)
    }

    @After fun close() {
        store.close()
        context.deleteDatabase(name)
    }

    private sealed interface Step
    private data class Add(val songs: List<Int>) : Step
    private data class Fail(val song: Int) : Step
    private data class Remove(val song: Int) : Step
    private data object Finish : Step
    private data class Hold(val song: Int) : Step
    private data object Release : Step
    private data object RemoveWaiting : Step
    private data object RemoveFailed : Step

    /**
     * Few songs, so that the same one comes often: queued twice, failed and tried again, cancelled
     * while it waits.
     */
    private val steps: Arb<Step> = arbitrary { source ->
        val random = source.random
        when (random.nextInt(12)) {
            0, 1, 2, 3 -> Add(List(random.nextInt(1, 6)) { random.nextInt(SONGS) })
            4, 5 -> Finish
            6, 7 -> Fail(random.nextInt(SONGS))
            8 -> Remove(random.nextInt(SONGS))
            9 -> Hold(random.nextInt(SONGS))
            10 -> Release
            else -> if (random.nextInt(4) == 0) RemoveWaiting else RemoveFailed
        }
    }

    /** The queue after [song] was asked for. One that failed waits again at the place it has. */
    private fun List<Download>.with(song: Track): List<Download> =
        if (any { it.track.id == song.id }) {
            map { if (it.track.id == song.id) Download(song) else it }
        } else {
            this + Download(song)
        }

    private fun song(index: Int) = Track(
        "s$index",
        "Song $index",
        "Artist",
        addedAt = 1_700_000_000_000L + index
    )

    @Test fun theQueueHoldsWhatASimpleListWouldHold() = runBlocking<Unit> {
        checkAll(Generated.onAndroid(120), Arb.list(steps, 1..40)) { series ->
            store.writableDatabase.delete("download_queue", null, null)
            val list = DownloadList(store)
            var expected = listOf<Download>()
            for ((index, step) in series.withIndex()) {
                val where = "after step ${index + 1} of $series"
                when (step) {
                    is Add -> {
                        var taken = 0
                        for (song in step.songs.map(::song)) {
                            if (expected.none {
                                    it.track.id == song.id && !it.failed
                                }
                            ) {
                                expected = expected.with(song)
                                taken++
                            }
                        }
                        assertEquals(where, taken, list.add(step.songs.map { Download(song(it)) }))
                    }

                    is Fail -> {
                        expected = expected.map {
                            if (it.track.id == "s${step.song}") {
                                it.copy(failed = true, error = "interrupted")
                            } else {
                                it
                            }
                        }
                        list.fail("s${step.song}", "interrupted")
                    }

                    is Remove -> {
                        val there = expected.any { it.track.id == "s${step.song}" && !it.failed }
                        assertEquals(where, there, list.remove("s${step.song}"))
                        if (there) expected = expected.filterNot { it.track.id == "s${step.song}" }
                    }

                    is Hold -> {
                        expected = expected.map {
                            when {
                                it.failed -> it
                                it.track.id == "s${step.song}" -> it.copy(error = "outage")
                                else -> it.copy(error = null)
                            }
                        }
                        list.hold("s${step.song}", "outage")
                    }

                    Release -> {
                        expected = expected.map { if (it.failed) it else it.copy(error = null) }
                        list.release()
                    }

                    Finish -> expected.firstOrNull { !it.failed }?.let { first ->
                        val _ = list.remove(checkNotNull(list.next()).track.id)
                        expected = expected - first
                    }

                    RemoveWaiting -> {
                        expected = expected.filter { it.failed }
                        list.removeWaiting()
                    }

                    RemoveFailed -> {
                        expected = expected.filterNot { it.failed }
                        list.removeFailed()
                    }
                }
                assertEquals(where, expected, list.rows(0, 1_000))
                assertEquals(where, expected.firstOrNull { !it.failed }, list.next())
                assertEquals(where, expected.any { !it.failed && it.error != null }, list.held())
                assertEquals(
                    where,
                    expected.count { !it.failed } to expected.count { it.failed },
                    list.waiting() to list.failed()
                )
                // A part of the queue, as the page reads it, is that part of the whole.
                assertEquals(where, expected.drop(2).take(3), list.rows(2, 3))
            }
        }
    }

    private companion object {
        const val SONGS = 8
    }
}
