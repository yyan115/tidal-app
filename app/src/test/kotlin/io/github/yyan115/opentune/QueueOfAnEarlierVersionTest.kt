package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The queue that version 0.8.5 saved, as the app finds it at the first start after an update. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueOfAnEarlierVersionTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val tracks by lazy { stage.songs(2, seconds = 3) }

    /**
     * Writes the queue as 0.8.5 does, into one file. A later version also writes the number of the
     * queue, which [number] stands for.
     */
    private fun save(
        index: Int,
        positionMs: Long,
        repeat: Int = Player.REPEAT_MODE_OFF,
        number: Long? = null,
        queue: List<Track> = tracks
    ) {
        val written = stage.app.getSharedPreferences("playback", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("queue", JsonCodec.encodeTracks(queue))
            .putString("manual", "")
            .putInt("index", index).putLong("position", positionMs)
            .putBoolean("shuffle", false).putInt("repeat", repeat)
        number?.let { written.putLong("number", it) }
        assertTrue(written.commit())
    }

    // Fixes: First press of Play staying silent after an update when the queue had finished
    @Test fun theFirstPressAfterAnUpdatePlaysAFinishedQueue() {
        save(index = 1, positionMs = 3_000)
        stage.restart()
        stage.model.togglePlay()
        stage.until("sound or an end") {
            stage.player.isPlaying || stage.player.playbackState == Player.STATE_ENDED
        }
        assertTrue("Nothing is heard", stage.player.isPlaying)
        stage.pass(1_000)
        assertEquals(1, stage.player.currentMediaItemIndex)
        assertTrue("At ${stage.player.currentPosition}", stage.player.currentPosition < 2_500)
    }

    // Fixes the kind (table): First press of Play staying silent after an update when the queue had finished
    @Test fun onlyAQueueThatHadFinishedStartsItsLastSongAgain() {
        class Row(val what: String, val expected: Long, val write: () -> Unit)
        // The last second of a song counts as its end, and nothing before it does.
        val rows = listOf(
            Row("at the end", 0) { save(1, 3_000) },
            Row("past the end", 0) { save(1, 3_400) },
            Row("one second before the end", 0) { save(1, 2_000) },
            Row("more than a second before the end", 1_999) { save(1, 1_999) },
            Row("at the end of an earlier song", 3_000) { save(0, 3_000) },
            Row("a queue that repeats", 3_000) { save(1, 3_000, Player.REPEAT_MODE_ALL) },
            Row("a song that repeats", 3_000) { save(1, 3_000, Player.REPEAT_MODE_ONE) },
            Row("a song of unknown length", 3_000) {
                save(1, 3_000, queue = tracks.map { it.copy(durationMs = 0) })
            },
            // This version saves the start of the song itself, so a place near the end is meant.
            Row("a queue of this version", 2_900) { save(1, 2_900, number = 7) }
        )
        for (row in rows) {
            row.write()
            stage.restart()
            assertEquals(row.what, row.expected, stage.player.currentPosition)
            stage.model.stopPlayback()
            stage.until("${row.what}: stopped") { stage.player.mediaItemCount == 0 }
        }
    }
}
