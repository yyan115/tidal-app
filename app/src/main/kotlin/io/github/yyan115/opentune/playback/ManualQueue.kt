package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.QueueOrder

/** The key in the metadata of a queue item that marks a track the listener added by hand. */
const val MANUAL_EXTRA = "manual"

/** Whether the listener added this item to the queue by hand. */
fun MediaItem.isManual(): Boolean = mediaMetadata.extras?.getBoolean(MANUAL_EXTRA) == true

/** The key in the metadata of a queue item that marks a similar song that Autoplay added. */
const val SIMILAR_EXTRA = "similar"

/** Whether Autoplay added this item after the songs that the listener started. */
fun MediaItem.isSimilar(): Boolean = mediaMetadata.extras?.getBoolean(SIMILAR_EXTRA) == true

/**
 * For each item of the queue as it is now, whether the listener added it by hand. An item is read
 * when its mark is asked for. The place of a new song depends only on the marks right after the
 * song that plays, so finding it in a queue of thousands of songs reads a few items.
 */
@UnstableApi
fun Player.manualMarks(): List<Boolean> {
    val queue = currentTimeline
    return object : AbstractList<Boolean>() {
        private val window = Timeline.Window()
        override val size = queue.windowCount
        override fun get(index: Int) = queue.getWindow(index, window).mediaItem.isManual()
    }
}

/**
 * The button to skip back: after the first seconds of a song it starts the song again, and within
 * them it goes to the song before.
 */
fun Player.skipBack() {
    if (currentPosition > RESTART_AFTER_MS) seekTo(0) else seekToPreviousMediaItem()
}

private const val RESTART_AFTER_MS = 3000

/** The number of items right after the current one that the listener added by hand. */
@UnstableApi
fun Player.leadingManual(): Int = QueueOrder.leadingManual(manualMarks(), currentMediaItemIndex)
