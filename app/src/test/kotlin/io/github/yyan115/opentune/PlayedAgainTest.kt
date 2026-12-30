package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Every time that a song is heard long enough, it is counted as played. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayedAgainTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    /** A listen counts after half a song and after 30 seconds, so these songs are longer. */
    private val song: Track by lazy {
        stage.songs(1, seconds = 31).single().also(stage.app.library::save)
    }

    private val plays get() = stage.app.library.topTracks(0).firstOrNull()?.plays ?: 0

    private fun untilTheQueueEnds() = stage.until("the queue ends") {
        stage.player.playbackState == Player.STATE_ENDED
    }

    private fun untilCounted(count: Int) = stage.until("$count plays are counted") {
        plays >= count
    }

    // Fixes: Song not counted when it is played again after the queue ended
    @Test fun aSongThatIsPlayedAgainAfterTheQueueEndedIsCounted() {
        stage.play(listOf(song))
        stage.pass(32_000)
        untilTheQueueEnds()
        untilCounted(1)
        // The button of play on the screen.
        stage.model.togglePlay()
        stage.until("the song plays again") { stage.player.isPlaying }
        stage.pass(32_000)
        untilTheQueueEnds()
        untilCounted(2)
        assertEquals(2, plays)
    }

    /** What the listener does at the end of the queue before the song plays again. */
    private val waysToPlayAgain = listOf<Pair<String, () -> Unit>>(
        "the button of play" to { stage.model.togglePlay() },
        "a press of play on a headset" to {
            val headset = stage.controller()
            headset.seekToDefaultPosition()
            headset.play()
        },
        // The player is still set to play, so the song starts from the seek.
        "the seek bar" to { stage.model.seek(0) },
        "a tap on the song in the queue" to { stage.model.jumpTo(0) },
        "repeat one, then play" to {
            stage.player.repeatMode = Player.REPEAT_MODE_ONE
            stage.model.togglePlay()
        }
    )

    // Fixes the kind (table): Song not counted when it is played again after the queue ended
    @Test fun everyWayToPlayASongAgainCountsIt() {
        stage.play(listOf(song))
        var counted = 0
        for ((what, playAgain) in waysToPlayAgain) {
            stage.pass(32_000)
            if (stage.player.repeatMode == Player.REPEAT_MODE_OFF) untilTheQueueEnds()
            counted++
            untilCounted(counted)
            assertEquals("Plays before $what", counted, plays)
            playAgain()
            stage.until("$what: the song plays again") { stage.player.isPlaying }
        }
        stage.player.repeatMode = Player.REPEAT_MODE_OFF
        stage.pass(32_000)
        untilCounted(counted + 1)
    }
}
