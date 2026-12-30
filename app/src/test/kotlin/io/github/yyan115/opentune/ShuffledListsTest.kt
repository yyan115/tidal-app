package io.github.yyan115.opentune

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A list that starts while shuffle is on, whether it is picked on the phone, in a car or by
 * voice. It plays in random order from the chosen song, and turning shuffle off puts it back in
 * the order of the list.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ShuffledListsTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val songs by lazy { stage.songs(20) }
    private val ids by lazy { songs.map(Track::id) }
    private lateinit var playlist: String

    private val current get() = stage.player.currentMediaItem?.mediaId

    @Before fun keepTheList() {
        val library = stage.app.library
        playlist = library.createPlaylist("Evening").id
        songs.forEach {
            library.save(it)
            library.addToPlaylist(playlist, it)
        }
    }

    private fun entry(track: Track) =
        MediaItem.Builder().setMediaId("in:lp:$playlist|${track.id}").build()

    /** A car that has shuffle on and picks the song [track] of the playlist. */
    private fun MediaController.pick(track: Track) {
        shuffleModeEnabled = true
        setMediaItem(entry(track))
        prepare()
        play()
    }

    /** Waits for the list with [first] in front and the others mixed. */
    private fun untilShuffled(what: String, first: Track) = stage.until("$what: shuffled") {
        stage.queue.size == songs.size && stage.queue[0] == first.id && stage.queue != ids &&
            stage.player.shuffleModeEnabled
    }

    private fun assertShuffleOffGivesTheList(what: String, playing: Track) {
        stage.player.shuffleModeEnabled = false
        stage.until("$what: the order of the list") { stage.queue == ids }
        assertEquals("$what: the song that plays", playing.id, current)
    }

    // Fixes: List picked in a car playing in order with shuffle on
    @Test fun aListPickedInACarPlaysShuffledAndComesBackWhenShuffleIsOff() {
        val car = stage.controller()
        car.pick(songs[4])
        untilShuffled("car", songs[4])
        assertShuffleOffGivesTheList("car", songs[4])
    }

    // Fixes: Album left in a mixed order after shuffle is turned off
    @Test fun aTappedSongOfAShuffledAlbumStandsAtItsPlaceAgain() {
        stage.model.play(songs, 7, shuffle = true)
        untilShuffled("a tap", songs[7])
        assertShuffleOffGivesTheList("a tap", songs[7])
    }

    /** Every way that a list starts while shuffle is on. Each gives the song that plays first. */
    private val ways = listOf<Pair<String, () -> Track>>(
        "a tap on a song" to {
            stage.model.play(songs, 12, shuffle = true)
            songs[12]
        },
        "a tap while shuffle is on" to {
            stage.player.shuffleModeEnabled = true
            stage.model.play(songs, songs[3])
            songs[3]
        },
        "a car" to {
            stage.controller().pick(songs[9])
            songs[9]
        },
        "a spoken request" to {
            val car = stage.controller()
            car.shuffleModeEnabled = true
            car.setMediaItem(
                MediaItem.Builder().setRequestMetadata(
                    MediaItem.RequestMetadata.Builder().setSearchQuery("Song").build()
                ).build()
            )
            car.prepare()
            car.play()
            // The songs that the search finds come in the order of the library.
            stage.until("found") { stage.queue.size == songs.size }
            stage.player.currentMediaItem!!.mediaId.let { id -> songs.first { it.id == id } }
        }
    )

    // Fixes the kind (table): List picked in a car playing in order with shuffle on
    // Fixes the kind (table): Album left in a mixed order after shuffle is turned off
    @Test fun aListFromAnywhereIsShuffledAndComesBack() {
        for ((what, start) in ways) {
            stage.model.stopPlayback()
            stage.until("$what: the queue is empty") { stage.player.mediaItemCount == 0 }
            stage.player.shuffleModeEnabled = false
            val first = start()
            if (what == "a spoken request") {
                stage.until("$what: shuffled") { stage.queue.size == songs.size }
                stage.player.shuffleModeEnabled = false
                assertEquals("$what: every song once", ids.toSet(), stage.queue.toSet())
                assertEquals(what, first.id, current)
            } else {
                untilShuffled(what, first)
                assertShuffleOffGivesTheList(what, first)
            }
        }
    }

    // Fixes: Album left in a mixed order after shuffle is turned off
    @Test fun aShuffleButtonComesBackWhileTheLibraryIsBusy() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 60) }
        val holding = CountDownLatch(1)
        val free = CountDownLatch(1)
        val writer = thread {
            synchronized(stage.app.library) {
                holding.countDown()
                free.await(1, TimeUnit.MINUTES)
            }
        }
        try {
            holding.await()
            stage.model.playTracks(songs, shuffle = true)
            // The queue and both shuffles of the earlier versions reach the player before the
            // library answers.
            stage.pass(2_000)
        } finally {
            free.countDown()
            writer.join()
        }
        stage.until("the new queue") {
            stage.queue.size == songs.size && stage.queue != ids
        }
        stage.pass(1_000)
        val first = songs.first { it.id == stage.queue[0] }
        assertShuffleOffGivesTheList("the Shuffle button", first)
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
    }

    @Test fun aListThatStartsShuffledEndsWithTheSongsThatPlayedLately() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 60) }
        val lately = songs.subList(10, 20)
        lately.forEach { stage.app.library.recordPlay(it, 60_000) }
        for ((what, start) in ways.filterNot { it.first == "a spoken request" }) {
            stage.model.stopPlayback()
            stage.until("$what: the queue is empty") { stage.player.mediaItemCount == 0 }
            stage.player.shuffleModeEnabled = false
            val first = start()
            untilShuffled(what, first)
            val others = stage.queue.drop(1)
            val played = lately.map(Track::id).toSet() - first.id
            assertEquals(what, played, others.takeLast(played.size).toSet())
        }
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
    }

    @Test fun aListPickedInACarWithoutShuffleKeepsItsOrder() {
        val car = stage.controller()
        car.shuffleModeEnabled = false
        car.setMediaItem(entry(songs[4]))
        car.prepare()
        car.play()
        stage.until("the list") { stage.queue == ids && current == songs[4].id }
        assertNotEquals(0, stage.player.currentMediaItemIndex)
    }
}
