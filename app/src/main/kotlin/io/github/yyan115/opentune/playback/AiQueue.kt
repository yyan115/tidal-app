package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** The mark on a queue item whose track TIDAL marks as AI-generated. */
const val AI_EXTRA = "ai"

fun MediaItem.isAi(): Boolean = mediaMetadata.extras?.getBoolean(AI_EXTRA) == true

/**
 * Takes every marked track out of the queue. The track that plays goes too, and the next one plays.
 * Every change of the queue gives the whole queue to Android again, so a removal for each track
 * held up the screen for a long queue. The tracks after the one that plays go in one change, the
 * tracks before it in a second one, and the track itself in a third one. A listener of the player
 * can change the queue during each of them, so the places are read again after each.
 */
fun Player.removeAiItems() {
    removeAiItems(currentMediaItemIndex + 1, mediaItemCount)
    removeAiItems(0, currentMediaItemIndex)
    if (currentMediaItem?.isAi() == true) removeMediaItem(currentMediaItemIndex)
}

/**
 * Takes the marked tracks from [start] to before [end] out in one change. The tracks before the
 * first marked one and after the last one are not touched, so that a track that is loaded already
 * stays loaded.
 */
private fun Player.removeAiItems(start: Int, end: Int) {
    val first = (start until end).firstOrNull { getMediaItemAt(it).isAi() } ?: return
    val last = (end - 1 downTo first).first { getMediaItemAt(it).isAi() }
    val kept = (first..last).map(::getMediaItemAt).filterNot(MediaItem::isAi)
    if (kept.isEmpty()) {
        removeMediaItems(first, last + 1)
    } else {
        replaceMediaItems(first, last + 1, kept)
    }
}
