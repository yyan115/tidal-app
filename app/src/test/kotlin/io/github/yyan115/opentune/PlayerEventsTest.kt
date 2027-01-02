package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.test.utils.StubPlayer
import io.github.yyan115.opentune.playback.PlayerEvents
import io.github.yyan115.opentune.playback.QuickList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the events of the player cost with a long queue, and that they name the right song. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayerEventsTest {
    private var read = 0

    /** A queue of the songs [names], which counts how often a song of it is read. */
    private inner class Songs(private val names: List<Int>) : Timeline() {
        override fun getWindowCount() = names.size

        override fun getWindow(
            windowIndex: Int,
            window: Window,
            defaultPositionProjectionUs: Long
        ): Window {
            read++
            val item = MediaItem.Builder().setMediaId("${names[windowIndex]}").build()
            return window.set(
                names[windowIndex], item, null, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, true,
                false, null, 0, 1_000_000, windowIndex, windowIndex, 0
            )
        }

        override fun getPeriodCount() = names.size

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
            read++
            return period.set(
                names[periodIndex],
                names[periodIndex],
                periodIndex,
                1_000_000,
                0,
                AdPlaybackState.NONE,
                false
            )
        }

        override fun getIndexOfPeriod(uid: Any) = names.indexOf(uid)

        override fun getUidOfPeriod(periodIndex: Int): Any = names[periodIndex]
    }

    /** A player at the song [place] of a list that is another object at each question. */
    private inner class Plays(private val names: List<Int>, private val place: Int) : StubPlayer() {
        override fun getCurrentTimeline(): Timeline = Songs(names)

        override fun getCurrentMediaItemIndex() = place

        override fun getCurrentPeriodIndex() = place

        override fun isPlayingAd() = false

        override fun getCurrentAdGroupIndex() = C.INDEX_UNSET

        override fun getCurrentAdIndexInAdGroup() = C.INDEX_UNSET

        override fun getCurrentPosition() = 500L

        override fun getContentPosition() = 500L

        override fun getTotalBufferedDuration() = 200L
    }

    // A song of a list with 10,000 songs started half a second late, for these readings alone.
    @Test fun anEventReadsAFewSongsOfALongQueue() {
        val songs = (0 until LONG).toList()
        val events = PlayerEvents(Clock.DEFAULT)
        events.setPlayer(Plays(songs, place = LONG - 1), Looper.getMainLooper())
        val song = MediaSource.MediaPeriodId(LONG - 1)
        events.updateMediaPeriodQueueInfo(listOf(song), song)
        val heard = mutableListOf<String>()
        events.addListener(object : AnalyticsListener {
            override fun onPlaybackStateChanged(event: AnalyticsListener.EventTime, state: Int) {
                val item = event.timeline.getWindow(event.windowIndex, Timeline.Window()).mediaItem
                heard += "${item.mediaId} at ${event.currentPlaybackPositionMs}"
            }
        })
        read = 0
        repeat(10) { events.onPlaybackStateChanged(Player.STATE_READY) }
        assertEquals(List(10) { "${LONG - 1} at 500" }, heard)
        assertTrue("Ten events read $read songs of $LONG", read < 200)
    }

    @Test fun aListIsTheSameInAnotherObjectAndNotWithOtherSongs() {
        val songs = listOf(1, 2, 3)
        assertEquals(QuickList(Songs(songs)), QuickList(Songs(songs)))
        assertEquals(QuickList(Songs(songs)).hashCode(), QuickList(Songs(songs)).hashCode())
        for (other in listOf(listOf(1, 2), listOf(4, 2, 3), listOf(1, 2, 4), emptyList())) {
            assertNotEquals("$other", QuickList(Songs(songs)), QuickList(Songs(other)))
        }
    }

    @Test fun aListGivesTheSongsThatItStandsFor() {
        val list = Songs(listOf(7, 8, 9))
        val quick = QuickList(list)
        assertEquals(3, quick.windowCount)
        assertEquals(3, quick.periodCount)
        for (place in 0..2) {
            assertEquals(
                list.getWindow(place, Timeline.Window()),
                quick.getWindow(place, Timeline.Window())
            )
            val uid = quick.getUidOfPeriod(place)
            assertEquals(place, quick.getIndexOfPeriod(uid))
            assertEquals(
                list.getPeriod(place, Timeline.Period(), true),
                quick.getPeriodByUid(uid, Timeline.Period())
            )
        }
    }

    private companion object {
        const val LONG = 10_000
    }
}
