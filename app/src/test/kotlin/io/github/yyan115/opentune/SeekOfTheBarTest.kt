package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.data.DebugLog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A drag of the bar of a song that the player has read stays a seek inside that song. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SeekOfTheBarTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private fun controls() = stage.app.debugLog.entries()
        .filter { it.category == DebugLog.Category.CTRL }.map { it.text }

    @Test fun theDebugLogCallsADragASeek() {
        stage.play(stage.songs(3))
        val before = controls().size
        stage.model.seek(20_000)
        stage.until("the song moved") { stage.player.currentPosition >= 20_000 }
        stage.pass(500)
        assertEquals(listOf("seek from the app"), controls().drop(before))
    }

    @Test fun aDragWhileASongBeforeLeavesStaysInItsSong() {
        val songs = stage.songs(3)
        stage.play(songs)
        stage.model.jumpTo(1)
        stage.until("the second song plays") {
            stage.player.currentMediaItemIndex == 1 && stage.player.isPlaying
        }
        stage.pass(500)
        stage.model.togglePlay()
        stage.pass(500)
        // The service takes a song out, and the screen has not heard of it at the drag.
        stage.player.removeMediaItem(0)
        stage.model.seek(30_000)
        stage.pass(800)
        assertEquals(songs[1].id, stage.player.currentMediaItem?.mediaId)
        assertEquals(30_000, stage.player.currentPosition)
    }
}
