package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** The mark on a queue item whose track TIDAL marks as AI-generated. */
const val AI_EXTRA = "ai"

fun MediaItem.isAi(): Boolean = mediaMetadata.extras?.getBoolean(AI_EXTRA) == true

/**
 * Takes every marked track out of the queue, from its end to its start. The track that plays goes
 * too, and the next one plays. A removal tells the listeners of the player before it returns, and a
 * listener can change the queue. So the length of the queue is read again for every position, and a
 * position that no longer exists is passed over.
 */
fun Player.removeAiItems() {
    var index = mediaItemCount - 1
    while (index >= 0) {
        if (index >= mediaItemCount) {
            index = mediaItemCount - 1
            continue
        }
        if (getMediaItemAt(index).isAi()) removeMediaItem(index)
        index--
    }
}
