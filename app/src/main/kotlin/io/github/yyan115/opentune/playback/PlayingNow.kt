package io.github.yyan115.opentune.playback

import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import io.github.yyan115.opentune.core.Track

/**
 * Names the song that is heard to [send], once for each listen. The player says that it is ready
 * before it makes a sound, so the word of the output counts: a song that is skipped before that,
 * and one that waits paused in a restored queue, is never named.
 */
@UnstableApi
internal class PlayingNow(private val send: (Track) -> Unit) : AnalyticsListener {
    private var unheard: Track? = null

    /** A listen of [track] starts, or none does any more. */
    fun listenStarts(track: Track?) {
        unheard = track
    }

    /** The output plays the song with [id]. */
    fun heard(id: String) {
        val track = unheard?.takeIf { it.id == id } ?: return
        unheard = null
        send(track)
    }

    override fun onAudioPositionAdvancing(
        eventTime: AnalyticsListener.EventTime,
        playoutStartSystemTimeMs: Long
    ) {
        val timeline = eventTime.timeline
        if (eventTime.windowIndex >= timeline.windowCount) return
        heard(timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem.mediaId)
    }
}
