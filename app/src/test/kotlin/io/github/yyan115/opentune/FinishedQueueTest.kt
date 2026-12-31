package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A queue that has played to its end, and the app that is started again after it. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class FinishedQueueTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    /** Plays [songs] songs to the end of the queue, ends the app and starts it again. */
    private fun finishAndComeBack(songs: Int) {
        stage.play(stage.songs(songs, seconds = 3))
        stage.player.seekTo(songs - 1, 2_000)
        stage.until("the queue ends") { stage.player.playbackState == Player.STATE_ENDED }
        stage.pass(1_500)
        stage.restart()
    }

    /** The song is heard from its beginning after one press of play. */
    private fun assertPlaysFromTheStart(what: String, songs: Int) {
        // A queue that stayed at its end ends again at the press, without a sound.
        stage.until("$what: sound or an end") {
            val ended = stage.player.playbackState == Player.STATE_ENDED
            stage.player.isPlaying || (stage.player.playWhenReady && ended)
        }
        assertTrue("$what: nothing is heard", stage.player.isPlaying)
        stage.pass(1_000)
        assertTrue(
            "$what: at ${stage.player.currentPosition}",
            stage.player.currentPosition < 2_500
        )
        assertTrue(what, stage.player.currentMediaItemIndex == songs - 1)
    }

    // Fixes: First press of Play after a finished queue staying silent
    @Test fun theFirstPressAfterAFinishedQueuePlays() {
        finishAndComeBack(songs = 1)
        stage.model.togglePlay()
        assertPlaysFromTheStart("the button of the app", 1)
    }

    // Fixes the kind (table): First press of Play after a finished queue staying silent
    @Test fun theFirstPressPlaysWhoeverGivesIt() {
        val presses = listOf<Pair<String, () -> Unit>>(
            "the button of the app" to { stage.model.togglePlay() },
            "a headset or a car" to { stage.controller().play() }
        )
        for ((what, press) in presses) {
            finishAndComeBack(songs = 2)
            press()
            assertPlaysFromTheStart(what, 2)
            stage.model.stopPlayback()
            stage.until("$what: stopped") { stage.player.mediaItemCount == 0 }
        }
    }
}
