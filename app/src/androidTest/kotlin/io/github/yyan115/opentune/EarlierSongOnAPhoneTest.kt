package io.github.yyan115.opentune

import android.content.ComponentName
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.holds
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A song from further back in the queue plays again on the phone although the player let its source
 * go in between: the phone decodes it from the place that the listener asks for, and the app does
 * not ask TIDAL for its stream a second time. A song from far back, whose address the player has
 * forgotten as well, plays from the cache of the streams without any request.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class EarlierSongOnAPhoneTest {
    @get:Rule(order = -5)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val outputs = AndroidOutputs()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val app get() = compose.activity.application as OpenTuneApp
    private val startedAt = System.currentTimeMillis()

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun connect(): MediaController {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        return onMain { MediaController.Builder(context, token).buildAsync() }
            .get(20, TimeUnit.SECONDS)
    }

    /** Waits until the phone plays the song at [place], as Android counts it. */
    private fun MediaController.hears(place: Int) {
        compose.waitUntil(20_000) { onMain { currentMediaItemIndex == place && isPlaying } }
        val heard = outputs.playedMs()
        compose.waitUntil(20_000) { outputs.playedMs() > heard + HEARD_MS }
    }

    /** Plays a queue of $count songs of the fake TIDAL and hands [use] a controller of it. */
    private fun queue(count: Int, use: (MediaController) -> Unit) {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val stream = FlacStream(assets.open("night-walk.flac").use { it.readBytes() })
        tidal.manifestFor = { id -> stream.manifest(tidal.audioAddress + id + "/") }
        tidal.audio += stream.files()
        val lengthMs = (stream.seconds * 1000).toLong()
        val songs = List(count) {
            Track("${FIRST_ID + it}", "Song $it", "Artist", "Album", "album-9", null, lengthMs)
        }
        val controller = connect()
        try {
            compose.awaitThePlayer(model)
            compose.runOnIdle {
                model.settings {
                    it.copy(
                        offline = false,
                        welcomeDone = true,
                        setupPending = false,
                        autoplay = false,
                        downloadSaved = false,
                        downloadPlayed = false
                    )
                }
                model.play(songs, 0, "", shuffle = false)
            }
            use(controller)
        } finally {
            onMain {
                controller.stop()
                controller.clearMediaItems()
                controller.release()
            }
        }
    }

    /** Goes back to the first song and hears it from [FROM_MS] on, and the next one after it. */
    private fun MediaController.hearsTheFirstSongAgain() {
        onMain { seekTo(0, FROM_MS) }
        hears(0)
        val position = onMain { currentPosition }
        assertTrue("The song plays from $position ms", position >= FROM_MS)
        onMain { seekToNextMediaItem() }
        hears(1)
    }

    private fun requestsForTheStreamOfTheFirstSong() =
        tidal.log.count { "tracks/$FIRST_ID/playbackinfopostpaywall" in it }

    /** How often the log of the app says [text] of the first song. */
    private fun logged(text: String) = app.debugLog.entries().count {
        it.at >= startedAt && it.song?.id == "$FIRST_ID" && it.text == text
    }

    private fun madeAgain() = logged("source: made again from its address")

    /** An output that stood still is opened again and asks for its song anew, so it is named. */
    private fun assertNoOutputStalled() {
        val stalls = app.debugLog.entries().filter {
            it.at >= startedAt && it.text.startsWith(Fault.OUTPUT_STALLED.text)
        }
        assertEquals("Outputs that stood still", emptyList<String>(), stalls.map { it.text })
    }

    @Test fun aSongFromBackInTheQueuePlaysAgainWithoutAskingForItsStream() = queue(SONGS) {
        it.hears(0)
        for (place in 1 until SONGS) {
            onMain { it.seekToNextMediaItem() }
            it.hears(place)
        }
        assertEquals("The source of the first song was still there", 0, madeAgain())
        it.hearsTheFirstSongAgain()
        assertNoOutputStalled()
        assertEquals("The source of the first song was made again", 1, madeAgain())
        assertEquals("Requests for its stream", 1, requestsForTheStreamOfTheFirstSong())
    }

    @Test fun aSongFromFarBackPlaysFromTheCacheWithoutAnyRequest() = queue(FAR_BACK) {
        it.hears(0)
        cacheHoldsAllOfTheFirstSong()
        for (place in 1 until FAR_BACK) {
            onMain { it.seekToNextMediaItem() }
            it.hears(place)
        }
        // Every request fails from here on, as without a network.
        tidal.manifestFor = { null }
        tidal.audio.clear()
        val asked = tidal.log.size
        onMain { it.seekTo(0, FROM_MS) }
        it.hears(0)
        val position = onMain { it.currentPosition }
        assertTrue("The song plays from $position ms", position >= FROM_MS)
        assertNoOutputStalled()
        assertEquals(
            "The first song came from the cache",
            1,
            logged("source: cache of the streams")
        )
        // The songs that the player prepares ahead of it are not all in the cache: a song that was
        // left soon after it was prepared can be in it in part.
        val since = tidal.log.drop(asked).filter { request ->
            "tracks/$FIRST_ID/playbackinfopostpaywall" in request || "/audio/$FIRST_ID/" in request
        }
        assertEquals("Requests for the first song", emptyList<String>(), since)
    }

    /**
     * Waits until every file of the stream of the first song is in the cache of the streams. What a
     * controller says of the buffer can be older than the cache.
     */
    private fun cacheHoldsAllOfTheFirstSong() {
        val address = tidal.audioAddress + "$FIRST_ID/"
        val parts = tidal.audio.size
        val cache = app.sources.streamingCache
        compose.waitUntil(20_000) {
            val files = cache.keys.filter { it.startsWith(address) }
            files.size == parts && files.all(cache::holds)
        }
    }

    private companion object {
        /**
         * More songs than the player keeps the source of, with the songs that it prepares ahead of
         * the one that plays: a source lets go only when another one is prepared.
         */
        const val SONGS = 16

        /** The same for the songs whose source or address the player keeps. */
        const val FAR_BACK = 45
        const val FIRST_ID = 9_100_000
        const val FROM_MS = 10_000L
        const val HEARD_MS = 300L
    }
}
