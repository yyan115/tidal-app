package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Songs that TIDAL does not give hold no other song up for long, however many they are. While
 * nothing arrives, WorkManager lets ten seconds more pass before each run.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadRefusedSongsTest {
    private val good = Track("2980000", "Good", "Good Artist")
    private var asked = 0

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    private fun refused(count: Int) =
        (1..count).map { Track("${298_0000 + it}", "Refused $it", "Refused Artist") }

    private fun stage(test: (DownloadStage) -> Unit) =
        DownloadStage(segments = false, picked = false, renames = true).use(test)

    /** A queue in which TIDAL gives the good song and no other one. */
    private fun DownloadStage.begin(queue: List<Track>, answer: () -> Pair<Int, String>) {
        clear()
        asked = 0
        val _ = app.downloads.list.add(queue.map { Download(it) })
        trouble = { request ->
            val stream = request.url.host == "api.example.test"
            if (stream) asked++
            if (stream && songOf(request) != good.id) answer() else null
        }
    }

    private fun DownloadStage.arrived() = app.library.get(good.id)?.onDevice == true

    /** The runs until the good song arrives, and none after [most]. */
    private fun DownloadStage.runs(most: Int): Int {
        var runs = 0
        while (!arrived() && runs < most) {
            run()
            runs++
        }
        return if (arrived()) runs else Int.MAX_VALUE
    }

    @Test fun aSongAmongRefusedOnesArrivesAfterFewRunsWhereverItStands() = stage { stage ->
        for ((count, most) in mapOf(12 to 3, 50 to 5, 1_000 to 9)) {
            val refused = refused(count)
            // The middle is the last place that the runs come to.
            val places = if (count < 1_000) (0..count step 5) + count else listOf(count / 2)
            for (place in places) {
                val name = "place $place among $count"
                stage.begin(refused.take(place) + good + refused.drop(place)) { 403 to "{}" }
                val runs = stage.runs(most)
                assertTrue("$name: $runs runs", runs <= most)
                // Each run asks for its first song again and for no other one, until the good one
                // arrives. Then three songs show that the others do not.
                assertTrue("$name: $asked requests", asked <= count + 1 + runs + 3)
                val left = stage.app.downloads.list.waiting() + stage.app.downloads.list.failed()
                assertEquals("No refused song left the queue: $name", count, left)
            }
        }
    }

    /** TIDAL refused every song for a while and gives one of them again, the one asked last. */
    @Test fun aSongThatWasRefusedBeforeHasItsTurnAgainInHalfAsManyRuns() = stage { stage ->
        val list = stage.app.downloads.list
        for (count in listOf(12, 50, 1_000)) {
            val refused = refused(count)
            stage.begin(refused + good) { 403 to "{}" }
            (refused + good).forEach { list.noteAsked(it.id) }
            list.hold(refused[0].id, "refused")
            // Each run asks for the first song and for two others.
            val runs = stage.runs(count)
            assertEquals("Runs among $count", count / 2, runs)
            assertTrue("$asked requests among $count", asked <= 3 * runs + 3)
        }
    }

    @Test fun aSongThatIsAddedBehindSongsWithoutAnAnswerArrivesInTheNextRun() = stage { stage ->
        val answers = mapOf<String, () -> Pair<Int, String>>(
            "refused" to { 403 to "{}" },
            "server down" to { 503 to "{}" },
            "no answer" to { throw SocketTimeoutException("timeout") }
        )
        for ((what, answer) in answers) {
            for (count in listOf(3, 12, 50)) {
                stage.begin(refused(count), answer)
                repeat(4) { stage.run() }
                val _ = stage.app.downloads.list.add(listOf(Download(good)))
                assertEquals("$count songs, $what", 1, stage.runs(1))
            }
        }
    }

    @Test fun aSongThatIsAskedForAgainIsTriedBeforeTheOthers() = stage { stage ->
        val queue = refused(30).toMutableList().apply { add(15, good) }
        var gives = false
        stage.begin(queue) { 403 to "{}" }
        val before = stage.trouble
        stage.trouble = { if (gives || songOf(it) != good.id) before(it) else 403 to "{}" }
        repeat(6) { stage.run() }
        assertEquals("Every song was asked", queue.size, stage.app.downloads.list.asked())
        // TIDAL gives the song from now on, and the listener asks for its album again.
        gives = true
        stage.app.downloads.add(listOf(good))
        assertEquals(1, stage.runs(1))
    }

    @Test fun aQueueThatNobodyMayDownloadIsAskedOnceAndThenLeftInPeace() = stage { stage ->
        stage.begin(refused(100)) { 403 to "{}" }
        repeat(7) { stage.run() }
        assertEquals("Every song was asked", 100, stage.app.downloads.list.asked())
        asked = 0
        repeat(10) { stage.run() }
        assertEquals("Three songs in each run", 30, asked)
        assertEquals("No song failed", 0, stage.app.downloads.list.failed())
        assertEquals("No song left the queue", 100, stage.app.downloads.list.waiting())
    }
}
