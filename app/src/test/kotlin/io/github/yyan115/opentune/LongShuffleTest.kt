package io.github.yyan115.opentune

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.unresolvedItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * A queue of a thousand songs changes its order in steps. The media session, which the notification
 * and a car read, follows each step.
 */
@UnstableApi
class LongShuffleTest : PlayerBase() {
    private var session: MediaSession? = null

    @After fun releaseSession() {
        session?.release()
    }

    private fun playingUid() = h.player.currentTimeline.getUidOfPeriod(h.player.currentPeriodIndex)

    private fun songs(count: Int) = List(count) { song(it % h.songs.tracks.size) }

    /** Runs what is left to do on the main thread and in the player. */
    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        h.settle()
    }

    private fun turnShuffle(on: Boolean) {
        h.player.shuffleModeEnabled = on
        settle()
    }

    private fun start(songs: List<Track>) {
        turnShuffle(on = false)
        h.setQueue(songs, songs.size / 2)
        settle()
    }

    @Test fun theOrderComesBackAfterSwitchesThatNothingRunsBetween() {
        val songs = songs(1_000)
        for (shuffled in listOf(false, true)) {
            for (switches in 1..6) {
                start(songs)
                turnShuffle(shuffled)
                repeat(switches) { h.player.shuffleModeEnabled = !h.player.shuffleModeEnabled }
                settle()
                turnShuffle(on = false)
                assertEquals(
                    "$switches switches with shuffle first ${if (shuffled) "on" else "off"}",
                    songs.map(Track::id),
                    ids()
                )
            }
        }
    }

    @Test fun switchesThatNothingRunsBetweenEndWhereTheyWouldOneByOne() {
        // A song added by hand can be shuffled to the front, behind the ones that are held there.
        // The next switch off then holds it as well, so each switch counts.
        val queue = List(8) { unresolvedItem(song(it % 6), manual = it in 2..4) }
        for (seed in 1..40) {
            val ends = listOf(true, false).map { oneByOne ->
                val player = ModelQueuePlayer(queue)
                val shuffled = shuffleOf(player, seed)
                for (on in listOf(true, false, true, false)) {
                    player.shuffleModeEnabled = on
                    shuffled.onShuffleModeEnabledChanged(on)
                    if (oneByOne) shadowOf(Looper.getMainLooper()).idle()
                }
                shadowOf(Looper.getMainLooper()).idle()
                player.songs
            }
            assertEquals("Seed $seed", ends[0], ends[1])
        }
    }

    @Test fun anotherQueueThatIsSetAsShuffleTurnsOffKeepsItsOrder() {
        start(songs(1_000))
        turnShuffle(on = true)
        h.player.shuffleModeEnabled = false
        // The same songs in another order, which the order from before shuffle must not touch.
        val other = songs(900).reversed()
        h.setQueue(other)
        settle()
        assertEquals(other.map(Track::id), ids())
    }

    @Test fun aSongThatIsAddedAsShuffleTurnsOffFollowsTheOrderThatComesBack() {
        val songs = songs(1_000)
        start(songs)
        turnShuffle(on = true)
        h.player.shuffleModeEnabled = false
        h.player.addMediaItem(h.item(song(2)))
        settle()
        assertEquals((songs + song(2)).map(Track::id), ids())
    }

    @Test fun theOrderOfALongQueueComesBackWhileTheMediaSessionFollows() {
        val songs = List(1_000) { song(it % h.songs.tracks.size) }
        val context = ApplicationProvider.getApplicationContext<Context>()
        session = MediaSession.Builder(context, h.player).build()
        h.setQueue(songs)
        h.settle()
        turnShuffle(on = true)
        // The listener goes on to a song far down the shuffled queue.
        h.player.seekTo(600, 1_000)
        h.settle()
        val playing = playingUid()
        turnShuffle(on = false)
        assertEquals(songs.map(Track::id), ids())
        assertEquals("The song that plays was not loaded again", playing, playingUid())
        assertEquals(1_000L, h.player.currentPosition)
    }
}
