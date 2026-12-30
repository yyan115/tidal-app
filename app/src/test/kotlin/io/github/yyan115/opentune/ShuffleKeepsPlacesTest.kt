package io.github.yyan115.opentune

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackCommands
import io.github.yyan115.opentune.playback.SavedQueueFiles
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Where the songs of a shuffled queue stand: after the queue of the last session is brought back,
 * and when shuffle is turned off after songs were added by hand.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ShuffleKeepsPlacesTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val songs by lazy { stage.songs(20) }

    private val current get() = stage.player.currentMediaItem?.mediaId

    /** Saves the queue of a last session with shuffle on, in the order of [queue]. */
    private fun save(queue: List<Track>, index: Int) {
        val snapshot = QueueSnapshot(
            queue.map(JsonCodec::storeTrack),
            queue.map { false },
            index,
            0,
            true,
            0
        )
        check(SavedQueueFiles(stage.app).newQueue(snapshot).commit())
    }

    /** What brings the queue back: the app at its start, and a press of play from outside. */
    private val ways = listOf<Pair<String, (MediaController) -> Unit>>(
        "the screen" to {
            val _ = it.sendCustomCommand(PlaybackCommands.Restore, Bundle.EMPTY)
        },
        "a press of play" to { it.play() }
    )

    private fun restoreWithAvoidRepeats(way: Pair<String, (MediaController) -> Unit>) {
        val (what, restore) = way
        val saved = songs.shuffled(kotlin.random.Random(7))
        stage.model.stopPlayback()
        stage.until("$what: empty") { stage.player.mediaItemCount == 0 }
        stage.player.shuffleModeEnabled = false
        save(saved, 3)
        restore(stage.controller())
        stage.until("$what: the queue is back") { stage.player.mediaItemCount == saved.size }
        stage.pass(2_000)
        assertEquals(what, saved.map(Track::id), stage.queue)
        assertEquals(what, saved[3].id, current)
    }

    // Fixes: Saved play queue shuffled again at every start with Avoid repeats on
    @Test fun aSavedShuffledQueueKeepsItsOrderWithAvoidRepeatsOn() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 60) }
        try {
            restoreWithAvoidRepeats(ways.first())
        } finally {
            stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
        }
    }

    // Fixes the kind (table): Saved play queue shuffled again at every start with Avoid repeats on
    @Test fun everyWayToBringTheQueueBackKeepsItsOrder() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 60) }
        try {
            ways.forEach(::restoreWithAvoidRepeats)
        } finally {
            stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
        }
    }

    private val album by lazy { stage.songs(6).map(Track::id) }
    private val hand by lazy {
        stage.songs(8).drop(6).map { it.copy(id = it.id.replace("song", "hand")) }
    }

    /** Plays the album with shuffle on and the first song chosen. */
    private fun shuffledAlbum() {
        stage.model.stopPlayback()
        stage.until("empty") { stage.player.mediaItemCount == 0 }
        stage.player.shuffleModeEnabled = false
        stage.model.play(stage.songs(6), 0, shuffle = true)
        stage.until("the shuffled album") { stage.queue.size == 6 && current == album[0] }
    }

    private fun queueByHand(track: Track, next: Boolean = false) {
        val size = stage.player.mediaItemCount
        stage.model.queue(track, next)
        stage.until("${track.id} is added") { stage.player.mediaItemCount == size + 1 }
    }

    private fun skip() {
        val before = stage.player.currentMediaItemIndex
        stage.model.next()
        stage.until("the next song") { stage.player.currentMediaItemIndex == before + 1 }
    }

    private fun turnShuffleOff() {
        stage.model.toggleShuffle()
        stage.until("shuffle is off") { !stage.player.shuffleModeEnabled }
        stage.pass(100)
    }

    // Fixes: Song added by hand moving to the end when shuffle is turned off
    @Test fun aSongAddedByHandThatPlaysStaysInItsPlace() {
        shuffledAlbum()
        queueByHand(hand[0], next = true)
        skip()
        turnShuffleOff()
        assertEquals(listOf(album[0], hand[0].id) + album.drop(1), stage.queue)
        assertEquals(hand[0].id, current)
    }

    /** Songs added by hand to the shuffled album, how far it then plays, and the order to get. */
    private inner class ByHand(
        val name: String,
        val add: () -> Unit,
        val skips: Int,
        val order: () -> List<String>
    )

    private val addedByHand by lazy {
        listOf(
            ByHand("one song later", { queueByHand(hand[0], next = true) }, 2) {
                listOf(album[0], hand[0].id) + album.drop(1)
            },
            ByHand(
                "two added",
                {
                    queueByHand(hand[0])
                    queueByHand(hand[1])
                },
                2
            ) { listOf(album[0], hand[0].id, hand[1].id) + album.drop(1) },
            ByHand("a song twice", { queueByHand(stage.songs(6)[3], next = true) }, 1) {
                listOf(album[0], album[3]) + album.drop(1)
            }
        )
    }

    // Fixes the kind (table): Song added by hand moving to the end when shuffle is turned off
    @Test fun songsAddedByHandStayBehindTheSongBeforeThem() {
        for (case in addedByHand) {
            shuffledAlbum()
            case.add()
            repeat(case.skips) { skip() }
            val playing = current
            val place = stage.player.currentMediaItemIndex
            turnShuffleOff()
            assertEquals(case.name, case.order(), stage.queue)
            assertEquals("${case.name}: the song that plays", playing, current)
            if (case.name == "a song twice") assertEquals(1, place)
        }
    }
}
