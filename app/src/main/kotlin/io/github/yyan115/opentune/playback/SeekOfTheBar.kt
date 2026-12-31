package io.github.yyan115.opentune.playback

import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi

/**
 * Moves the song that plays to [position], as the bar of the player does. A song that the player
 * has not read, such as the one a queue stands on after a removal ran it out, takes no seek inside
 * itself, only one to its place in the queue. Every other seek stays inside the song, so that it
 * does not count as a choice of another song.
 */
@UnstableApi
fun Player.seekByBar(position: Long) {
    val place = currentMediaItemIndex
    val unread = place < currentTimeline.windowCount &&
        currentTimeline.getWindow(place, Timeline.Window()).isPlaceholder
    if (unread) seekTo(place, position) else seekTo(position)
}
