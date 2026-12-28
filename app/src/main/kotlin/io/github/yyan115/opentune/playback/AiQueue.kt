package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/** The mark on a queue item whose track TIDAL marks as AI-generated. */
const val AI_EXTRA = "ai"

fun MediaItem.isAi(): Boolean = mediaMetadata.extras?.getBoolean(AI_EXTRA) == true

/**
 * Takes every marked track out of the queue. The track that plays goes too, and the next one plays.
 * Every change of the queue gives the whole queue to Android again, so a removal for each track
 * held up the screen for a long queue. The tracks around the one that plays go together, and the
 * one that plays in a change of its own.
 */
@UnstableApi
fun Player.removeAiItems() {
    val place = removeBesideCurrent { _, item -> item.isAi() }
    removeLeftCurrent(place) { it.isAi() }
}

/**
 * [removeAiItems] for a call from a listener of the player. The track that plays and the ones after
 * it leave at once. The tracks before it can only leave after that call, see [changeQueue]. Returns
 * whether there are such tracks, which the caller then takes out with [removeAiItems].
 */
@UnstableApi
fun Player.removeAiItemsInListener(): Boolean {
    val current = currentMediaItemIndex
    if ((0 until current).none { getMediaItemAt(it).isAi() }) {
        removeAiItems()
        return false
    }
    val left = removeBesideCurrent { place, item -> place > current && item.isAi() }
    removeLeftCurrent(left) { it.isAi() }
    return true
}
