package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.SavedQueueFiles
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Shuffle turned off after the app was closed and opened again puts the songs back in order. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ShuffleAfterRestartTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val songs by lazy { stage.songs(20) }
    private val ids by lazy { songs.map(Track::id) }

    private val current get() = stage.player.currentMediaItem?.mediaId

    private fun savedShuffle() = SavedQueueFiles(stage.app).values()["shuffle"] as? Boolean

    /** Starts the list shuffled from the song [start], and waits until the queue is saved. */
    private fun shuffled(start: Int) {
        stage.model.play(songs, start, shuffle = true)
        stage.until("the shuffled queue") {
            stage.queue.size == songs.size && current == ids[start] && stage.queue != ids
        }
        stage.until("it is saved") { savedShuffle() == true && saved() == stage.queue }
    }

    private fun saved(): List<String> = SavedQueue.read(SavedQueueFiles(stage.app).values()) {
        JsonCodec.decodeTracks(it)
    }?.tracks?.map(Track::id).orEmpty()

    private fun assertOrderComesBack(what: String, playing: String) {
        stage.until("$what: the queue is back") { stage.player.mediaItemCount == songs.size }
        stage.player.shuffleModeEnabled = false
        stage.until("$what: the order of the list") { stage.queue == ids }
        assertEquals("$what: the song that plays", playing, current)
    }

    // Fixes: Shuffle turned off after a restart changing nothing
    @Test fun theOrderFromBeforeShuffleComesBackAfterARestart() {
        shuffled(4)
        stage.restart()
        assertOrderComesBack("after a restart", ids[4])
    }

    // Fixes the kind (table): Shuffle turned off after a restart changing nothing
    @Test fun theOrderComesBackWhereverTheListStartedAndAfterMoreThanOneStart() {
        for (start in listOf(0, 9, ids.lastIndex)) {
            shuffled(start)
            // The player resolves the songs that it prepares, which gives it other objects.
            stage.pass(5_000)
            stage.model.next()
            stage.until("the next song") { stage.player.currentMediaItemIndex == 1 }
            val playing = current!!
            stage.until("it is saved") {
                saved() == stage.queue && SavedQueueFiles(stage.app).values()["index"] == 1
            }
            repeat(2) { stage.restart() }
            assertOrderComesBack("from $start", playing)
            stage.model.stopPlayback()
            stage.until("the queue is empty") { stage.player.mediaItemCount == 0 }
        }
    }
}
