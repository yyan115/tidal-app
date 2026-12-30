package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What a car, a headset or another app asks the player to play. A request that names no song of the
 * app must not take the place of the queue.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class RequestedSongsTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private fun request(configure: MediaItem.Builder.() -> Unit) =
        MediaItem.Builder().apply(configure).build()

    private fun spoken(words: String) = request {
        setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(words).build())
    }

    /** Sends [items] as a new queue, the way a car does for a spoken request. */
    private fun MediaController.ask(items: List<MediaItem>) {
        setMediaItems(items)
        prepare()
        play()
    }

    /**
     * Asks for [items] while two songs play. The songs asked for afterwards are behind them when
     * the request has been answered, because the session answers one command after the other.
     */
    private fun assertLeavesTheQueue(what: String, items: List<MediaItem>) {
        val songs = stage.songs(3)
        stage.play(songs.take(2))
        stage.app.library.save(songs[2])
        val car = stage.controller()
        car.ask(items)
        car.addMediaItem(request { setMediaId(songs[2].id) })
        stage.until("$what: the song asked for afterwards is in the queue") {
            songs[2].id in stage.queue
        }
        assertEquals(what, songs.map(Track::id), stage.queue)
        assertEquals("$what: the song", 0, stage.player.currentMediaItemIndex)
        assertTrue("$what: the music goes on", stage.player.isPlaying)
    }

    // Fixes: Play queue emptied by a spoken request in a car that finds no song
    @Test fun aSpokenRequestThatFindsNoSongLeavesTheQueue() =
        assertLeavesTheQueue("a spoken request", listOf(spoken("zzqx no such song")))

    // Fixes the kind (table): Play queue emptied by a spoken request in a car that finds no song
    @Test fun everyRequestThatNamesNoSongLeavesTheQueue() {
        val cases = listOf(
            "an id that the app does not know" to listOf(request { setMediaId("12345") }),
            "a song of a list that is gone" to
                listOf(request { setMediaId("in:recent|12345") }),
            "an address that the app does not open" to listOf(
                request {
                    setRequestMetadata(
                        MediaItem.RequestMetadata.Builder()
                            .setMediaUri(Uri.parse("https://example.org/a.mp3")).build()
                    )
                }
            ),
            "two songs that the app does not know" to
                listOf(request { setMediaId("1") }, request { setMediaId("2") })
        )
        for ((what, items) in cases) {
            assertLeavesTheQueue(what, items)
        }
    }
}
