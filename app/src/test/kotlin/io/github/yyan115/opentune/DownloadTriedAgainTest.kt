package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRetry
import java.net.SocketException
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A song that the listener asks for again begins as if it had never been tried, and a song whose
 * download failed keeps its place in the queue when it is tried again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadTriedAgainTest {
    private val songs = (1..5).map { Track("297000$it", "Again $it", "Again Artist") }

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    /** What takes a song out of the queue before the listener asks for it again. */
    private val ways = mapOf<String, (DownloadStage) -> Unit>(
        "a cancel" to { it.app.downloads.cancel(it.song.id) },
        "a cancel of all downloads" to { it.app.downloads.cancelAll() },
        "a sign-out" to {
            val _ = it.app.downloads.stopAll()
            it.app.downloads.dropKept(null)
        }
    )

    // Fixes: Download failing too early when it was cancelled after some tries and queued again
    // Fixes the kind (table): Download failing too early when it was cancelled after some tries and queued again
    @Test fun aSongThatLeftTheQueueHasAllOfItsTriesWhenItComesBack() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            for ((way, leave) in ways) {
                for (tries in 1 until DownloadRetry.TRIES) {
                    val name = "$way after $tries tries"
                    stage.clear()
                    stage.queue()
                    var broken = 0
                    stage.trouble = {
                        broken++
                        throw SocketException("Connection reset")
                    }
                    stage.run {
                        // The song waits for its next try when nothing is transferred.
                        val waits = stage.app.downloads.transfer.value == null
                        if (broken == tries && waits && stage.waits) leave(stage)
                    }
                    assertEquals("$name: the tries before", tries, broken)
                    assertTrue(name, !stage.waits)
                    stage.queue()
                    // The connection breaks off as often as a song survives.
                    broken = 0
                    stage.trouble = {
                        if (++broken <
                            DownloadRetry.TRIES
                        ) {
                            throw SocketException("Connection reset")
                        }
                        null
                    }
                    stage.run()
                    assertTrue("$name: ${stage.log()}", stage.saved)
                    assertEquals(name, ListenableWorker.Result.success(), stage.result)
                }
            }
        }

    @Test fun aFailedSongThatIsTriedAgainIsTheNextOneWhereverItStands() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            val list = stage.app.downloads.list
            for (failed in songs.indices) {
                stage.clear()
                val _ = list.add(songs.map { Download(it) })
                list.fail(songs[failed].id, "interrupted")
                // The listener asks for the song alone, and for the whole list with it.
                val asked = if (failed % 2 == 0) listOf(songs[failed]) else songs
                assertEquals("$failed", 1, list.add(asked.map { Download(it) }))
                assertEquals("$failed", songs.map { Download(it) }, list.rows(0, 10))
                assertEquals("$failed", 1, list.add(listOf(Download(songs[0].copy(id = "new")))))
                assertEquals("$failed", "new", list.rows(5, 1).single().track.id)
                val order = mutableListOf<String>()
                stage.run {
                    val now = stage.app.downloads.transfer.value?.trackId
                    if (now != null && now != order.lastOrNull()) order += now
                }
                assertEquals("$failed", songs.map { it.id } + "new", order)
            }
        }

    @Test fun aSongThatWasSetAsideHasAllOfItsTriesAfterACancelOfAllDownloads() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            var broken = 0
            fun breakOff(times: Int): (Request) -> Pair<Int, String>? = { request ->
                if (songOf(request) == stage.song.id && ++broken <= times) {
                    throw SocketException("Connection reset")
                }
                null
            }
            stage.clear()
            stage.queue()
            val _ = stage.app.downloads.list.add(listOf(Download(songs[0])))
            stage.trouble = breakOff(DownloadRetry.TRIES)
            stage.run { place ->
                // The other song is asked for when the first one has no try left.
                val another = stage.app.downloads.transfer.value?.trackId == songs[0].id
                if (another && stage.places[place] == "a request for playbackinfopostpaywall") {
                    stage.app.downloads.cancelAll()
                }
            }
            assertEquals("The tries before the cancel", DownloadRetry.TRIES, broken)
            assertEquals("Nothing waits", 0, stage.app.downloads.list.waiting())
            broken = 0
            stage.trouble = breakOff(DownloadRetry.TRIES - 1)
            stage.queue()
            stage.run()
            assertTrue("${stage.log()}", stage.saved)
            assertEquals(ListenableWorker.Result.success(), stage.result)
        }
}
