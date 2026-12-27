package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRetry
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlin.random.Random
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A time in which TIDAL gives no song takes no song from the queue: all of them wait, the reason
 * shows once, and they arrive when the trouble is over. A song that TIDAL does not give while it
 * gives others fails by itself and holds nobody up.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadTroubleTest {
    /**
     * An answer that a song can get in the place of its stream or, for [audio], of its audio. It is
     * [clear] when another try cannot help the song. [code] is the reason that the app shows.
     */
    private class Trouble(
        val name: String,
        val code: String,
        val audio: Boolean = false,
        val clear: Boolean = false,
        private val answer: (Request) -> Pair<Int, String>?
    ) {
        fun of(songs: Set<String>): (Request) -> Pair<Int, String>? = { request ->
            val stream = request.url.host == "api.example.test"
            if (stream != audio && songOf(request) in songs) answer(request) else null
        }

        override fun toString() = name
    }

    private val troubles = listOf(
        Trouble("server down", "problem:HTTP_SERVER:503") { 503 to "{}" },
        Trouble("too many requests", "problem:HTTP_RATE_LIMIT:429") { 429 to "{}" },
        Trouble("page of a proxy", "problem:UNREADABLE_RESPONSE:502") { 200 to "<html></html>" },
        Trouble("no answer", "interrupted") { throw SocketTimeoutException("timeout") },
        Trouble("audio server down", "interrupted", audio = true) { 503 to "" },
        Trouble("audio breaks off", "interrupted", audio = true) { throw SocketException("reset") },
        Trouble("refused", "problem:HTTP_FORBIDDEN:403", clear = true) { 403 to "{}" },
        Trouble("not signed in for it", "problem:SESSION_EXPIRED:401", clear = true) {
            401 to "{}"
        },
        Trouble("preview", "problem:PREVIEW_ONLY:403", clear = true) {
            200 to """{"assetPresentation":"PREVIEW","audioQuality":"HIGH"}"""
        }
    )

    private val songs = (1..6).map { Track("290000$it", "Trouble $it", "Trouble Artist") }

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    private fun stage(segments: Boolean = true, test: (DownloadStage) -> Unit) =
        DownloadStage(segments, picked = false, renames = true).use(test)

    /** Runs [test] for each trouble, and for the audio in segments as well as in one file. */
    private fun each(test: (DownloadStage, Trouble) -> Unit) {
        stage { stage -> troubles.forEach { test(stage, it) } }
        stage(segments = false) { stage ->
            troubles.filter { it.audio }.forEach { test(stage, it) }
        }
    }

    private fun DownloadStage.begin(queue: List<Track> = songs) {
        clear()
        val _ = app.downloads.list.add(queue.map { Download(it) })
    }

    private fun DownloadStage.rows() = app.downloads.list.rows(0, 100)
    private fun DownloadStage.failed() = rows().filter { it.failed }
    private fun DownloadStage.reasons() = rows().filter { !it.failed }.mapNotNull { it.error }
    private fun DownloadStage.arrived(track: Track) = app.library.get(track.id)?.onDevice == true
    private fun List<Download>.ids() = map { it.track.id }

    // Fixes: Waiting downloads failing one after another during an outage of TIDAL
    // Fixes the kind (table): Waiting downloads failing one after another during an outage of TIDAL
    @Test fun aTroubleOfEverySongLeavesTheQueueAsItIs() = each { stage, trouble ->
        stage.begin()
        stage.trouble = trouble.of(songs.map { it.id }.toSet())
        repeat(4) { run ->
            stage.run()
            val name = "$trouble, run $run"
            assertEquals(name, songs.map { it.id }, stage.rows().ids())
            assertEquals(name, emptyList<Download>(), stage.failed())
            assertEquals("The reason shows once: $name", listOf(trouble.code), stage.reasons())
            assertEquals(name, ListenableWorker.Result.retry(), stage.result)
            // The first run gives a song all of its tries. While TIDAL refuses the songs, the
            // second one asks for the three that are left as well. The runs after it only look
            // whether the trouble is over.
            val asked = stage.places.count { it == "a request for playbackinfopostpaywall" }
            val most = when {
                run == 0 -> 2 * (DownloadRetry.TRIES + 2)
                run == 1 && trouble.clear -> 2 * 4
                else -> 2 * 3
            }
            assertTrue("$asked requests for a stream: $name", asked <= most)
        }
        stage.trouble = { null }
        stage.run()
        assertEquals("After $trouble", emptyList<Download>(), stage.rows())
        assertTrue("After $trouble", songs.all { stage.arrived(it) })
    }

    @Test fun aSongWithATroubleOfItsOwnFailsAndTheOthersArrive() = each { stage, trouble ->
        // The first song, and one behind it that is another one for each trouble.
        for (place in listOf(0, 1 + troubles.indexOf(trouble) % (songs.size - 2))) {
            val bad = songs[place]
            val name = "$trouble at place $place"
            stage.begin()
            stage.trouble = trouble.of(setOf(bad.id))
            stage.run()
            assertEquals(name, listOf(bad.id), stage.rows().ids())
            assertEquals(name, listOf(trouble.code), stage.failed().map { it.error })
            assertTrue(name, (songs - bad).all { stage.arrived(it) })
            assertEquals(name, ListenableWorker.Result.success(), stage.result)
        }
    }

    @Test fun aSongAloneWaitsWithItsReasonUntilAnotherOneGetsThrough() = each { stage, trouble ->
        val (alone, next) = songs
        stage.begin(listOf(alone))
        stage.trouble = trouble.of(setOf(alone.id))
        repeat(2) { stage.run() }
        // Nobody can tell whether the trouble is one of the song. A clear answer fails it.
        assertEquals("$trouble", if (trouble.clear) 1 else 0, stage.failed().size)
        assertEquals("$trouble", listOf(trouble.code), stage.rows().map { it.error })
        val _ = stage.app.downloads.list.add(listOf(Download(next)))
        stage.run()
        assertTrue("$trouble", stage.arrived(next))
        assertEquals("$trouble", listOf(trouble.code), stage.failed().map { it.error })
    }

    // Fixes the kind (generated): Waiting downloads failing one after another during an outage of TIDAL
    @Test fun whateverTroubleComesTheGoodSongsArriveAndOnlyTheBadOnesFail() = stage { stage ->
        for (seed in 1L..12L) {
            val random = Random(seed)
            val queue = (10 until 10 + random.nextInt(2, 12)).map {
                songs[0].copy(id = "29000$it", title = "Song $it")
            }
            val bad = queue.filter { random.nextInt(3) == 0 }.map { it.id }.toSet()
            val own = troubles.random(random)
            val everyone = troubles.random(random)
            stage.begin(queue)
            // An outage comes and goes for a while, and the bad songs stay bad after it.
            repeat(random.nextInt(1, 5)) {
                val down = random.nextInt(3) > 0
                val ofAll = everyone.of(queue.map { it.id }.toSet())
                val ofBad = own.of(bad)
                stage.trouble = { if (down) ofAll(it) ?: ofBad(it) else ofBad(it) }
                stage.run()
            }
            stage.trouble = own.of(bad)
            repeat(queue.size + 4) { stage.run() }
            val name = "seed $seed, $own for $bad, $everyone for all"
            val good = queue.filter { it.id !in bad }
            assertEquals(name, emptyList<Track>(), good.filterNot { stage.arrived(it) })
            assertTrue(name, bad.containsAll(stage.rows().ids()))
        }
    }

    /**
     * What the listener can do with a song that is set aside, while the run asks TIDAL for another
     * one to see what is at fault. Then the listener asks for the songs again.
     */
    private val leaves = mapOf<String, (DownloadStage) -> List<Track>>(
        "a cancel" to {
            it.app.downloads.cancel(songs[0].id)
            listOf(songs[0])
        },
        "a cancel of all downloads" to {
            it.app.downloads.cancelAll()
            songs
        }
    )

    @Test fun aSongThatWasSetAsideAndIsAskedForAgainStartsOver() = each { stage, trouble ->
        for ((way, leave) in leaves) {
            val name = "$way after $trouble"
            stage.begin()
            stage.trouble = trouble.of(setOf(songs[0].id))
            var left = false
            stage.run { place ->
                val asksForNext = stage.app.downloads.transfer.value?.trackId == songs[1].id &&
                    stage.places[place] == "a request for playbackinfopostpaywall"
                if (asksForNext && !left) {
                    left = true
                    val again = leave(stage)
                    stage.trouble = { null }
                    val _ = stage.app.downloads.list.add(again.map { Download(it) })
                }
            }
            assertTrue("The song was set aside: $name", left)
            assertEquals(name, emptyList<Download>(), stage.rows())
            assertTrue(name, songs.all { stage.arrived(it) })
        }
    }
}
