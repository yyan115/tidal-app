package io.github.yyan115.opentune.playback

import androidx.media3.common.AdPlaybackState
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi

/**
 * The timeline that the player gets of a song: the window and the periods of the timeline [source],
 * with the same lengths, `name` as the name of the first period, [item] as the item and no
 * manifest. The player library keeps it for as long as the song is in the queue, and older ones for
 * the events that it reports, so it holds nothing that the source of the song was made of.
 */
@UnstableApi
class ShapeTimeline(source: Timeline, item: MediaItem, name: Any) : Timeline() {
    private val window = source.getWindow(0, Window()).also {
        it.manifest = null
        it.mediaItem = item
    }
    private val periods = List(source.periodCount) { index ->
        source.getPeriod(index, Period(), true).also { if (index == 0) it.uid = name }
    }

    override fun getWindowCount() = 1

    override fun getWindow(
        windowIndex: Int,
        window: Window,
        defaultPositionProjectionUs: Long
    ): Window {
        val kept = this.window
        return window.set(
            kept.uid,
            kept.mediaItem,
            null,
            kept.presentationStartTimeMs,
            kept.windowStartTimeMs,
            kept.elapsedRealtimeEpochOffsetMs,
            kept.isSeekable,
            kept.isDynamic,
            kept.liveConfiguration,
            kept.defaultPositionUs,
            kept.durationUs,
            kept.firstPeriodIndex,
            kept.lastPeriodIndex,
            kept.positionInFirstPeriodUs
        ).also { it.isPlaceholder = kept.isPlaceholder }
    }

    override fun getPeriodCount() = periods.size

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        val kept = periods[periodIndex]
        return period.set(
            kept.id.takeIf { setIds },
            kept.uid.takeIf { setIds },
            0,
            kept.durationUs,
            kept.positionInWindowUs,
            AdPlaybackState.NONE,
            kept.isPlaceholder
        )
    }

    override fun getIndexOfPeriod(uid: Any) = periods.indexOfFirst { it.uid == uid }

    override fun getUidOfPeriod(periodIndex: Int): Any = checkNotNull(periods[periodIndex].uid)
}
