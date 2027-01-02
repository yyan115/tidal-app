package io.github.yyan115.opentune.playback

import android.os.Looper
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.DefaultAnalyticsCollector

/**
 * Tells the listeners of the player what it does. For each event, the collector of the player
 * library compares the list that it knows with the list of the player, song by song, and the two
 * are often different objects with the same songs. A start has many events, so with thousands of
 * songs these comparisons took half of its time on the main thread. This one gets lists that are
 * compared by their size and their ends. The answer only decides which position an event names, and
 * the listeners of the app do not read it.
 */
@UnstableApi
internal class PlayerEvents(clock: Clock) : DefaultAnalyticsCollector(clock) {
    override fun setPlayer(player: Player, looper: Looper) =
        super.setPlayer(WithQuickLists(player), looper)

    private class WithQuickLists(player: Player) : ForwardingPlayer(player) {
        private var last = QuickList(Timeline.EMPTY)

        override fun getCurrentTimeline(): Timeline {
            val now = super.getCurrentTimeline()
            if (last.list !== now) last = QuickList(now)
            return last
        }
    }
}

/** The timeline [list], which is compared without a look at each song. */
@UnstableApi
internal class QuickList(val list: Timeline) : Timeline() {
    override fun getWindowCount() = list.windowCount

    override fun getWindow(
        windowIndex: Int,
        window: Window,
        defaultPositionProjectionUs: Long
    ): Window = list.getWindow(windowIndex, window, defaultPositionProjectionUs)

    override fun getPeriodCount() = list.periodCount

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
        list.getPeriod(periodIndex, period, setIds)

    override fun getPeriodByUid(periodUid: Any, period: Period): Period =
        list.getPeriodByUid(periodUid, period)

    override fun getIndexOfPeriod(uid: Any) = list.getIndexOfPeriod(uid)

    override fun getUidOfPeriod(periodIndex: Int): Any = list.getUidOfPeriod(periodIndex)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QuickList) return false
        return list === other.list || ends() == other.ends()
    }

    override fun hashCode() = ends().hashCode()

    private fun ends(): List<Any> = if (list.isEmpty) {
        emptyList()
    } else {
        listOf(
            list.windowCount,
            list.periodCount,
            list.getUidOfPeriod(0),
            list.getUidOfPeriod(list.periodCount - 1)
        )
    }
}
