package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A listener who plays a few seconds again and again moves to places that are close to each other.
 * The output plays all the time, so none of these moves is an output that stands still.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class MovesCloseByTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private fun stalls() = stage.app.debugLog.entries().map { it.text }
        .filter { it.startsWith("output stalled") }

    /** Moves in turn to each of [places] every 900 ms, for 18 seconds. */
    private fun moveBetween(places: List<Long>) {
        stage.play(stage.songs(1, seconds = 30))
        stage.until("the song is heard") { stage.player.currentPosition > 1_000 }
        repeat(20) {
            stage.player.seekTo(places[it % places.size])
            stage.pass(900)
        }
    }

    // Fixes: Playback interrupted or paused after moves of the position to places close by
    @Test fun aPlaceThatIsPlayedAgainAndAgainPlaysOn() {
        moveBetween(listOf(2_000L))
        assertEquals(emptyList<String>(), stalls())
        assertNull(stage.app.outputStopped.value)
        assertTrue("The song plays on", stage.player.isPlaying)
    }

    // Fixes the kind (table): Playback interrupted or paused after moves of the position to places close by
    @Test fun noMoveToAPlaceCloseByReadsAsAStandingOutput() {
        val ways = mapOf(
            "back and a little forward" to listOf(10_000L, 10_800L),
            "around a place" to listOf(5_000L, 5_600L, 5_300L),
            "to the start" to listOf(0L),
            "near the end" to listOf(28_000L)
        )
        ways.forEach { (way, places) ->
            moveBetween(places)
            assertEquals(way, emptyList<String>(), stalls())
            assertNull(way, stage.app.outputStopped.value)
            stage.model.stopPlayback()
            stage.until("the queue is empty") { stage.player.mediaItemCount == 0 }
        }
    }
}
