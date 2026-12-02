package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** The mark on a queue item whose track TIDAL marks as AI-generated. */
const val AI_EXTRA = "ai"

fun MediaItem.isAi(): Boolean = mediaMetadata.extras?.getBoolean(AI_EXTRA) == true

/**
 * Takes every marked track out of the queue. While the listener does not allow AI content, the service calls it when the queue changes and when the
 * setting is turned off, so that such a track never plays, whichever way it came into the queue. The track that plays goes too, and the next one plays.
 */
fun Player.removeAiItems() {
    for (index in mediaItemCount - 1 downTo 0) if (getMediaItemAt(index).isAi()) removeMediaItem(index)
}
