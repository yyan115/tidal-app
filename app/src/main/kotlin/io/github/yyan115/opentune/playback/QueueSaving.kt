package io.github.yyan115.opentune.playback

import android.content.SharedPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.SavedQueue

/** The queue of the player as it is written to the device. */
fun Player.queueSnapshot(): QueueSnapshot {
    val items = (0 until mediaItemCount).map(::getMediaItemAt)
    return QueueSnapshot(
        items.map { it.songRecord ?: "{}" },
        items.map { it.isManual() },
        currentMediaItemIndex.coerceAtLeast(0),
        currentPosition.coerceAtLeast(0),
        shuffleModeEnabled,
        repeatMode
    )
}

/** Puts [snapshot] under the names that [SavedQueue] reads. The caller writes it. */
fun SharedPreferences.Editor.putQueue(snapshot: QueueSnapshot): SharedPreferences.Editor =
    putString("queue", snapshot.tracksJson())
        .putString("manual", snapshot.manualMarks())
        .putInt("index", snapshot.index)
        .putLong("position", snapshot.positionMs)
        .putBoolean("shuffle", snapshot.shuffle)
        .putInt("repeat", snapshot.repeat)

/** Puts the saved [queue] into the player without playing. [items] holds an item for each track. */
fun Player.restore(queue: SavedQueue.Restored, items: List<MediaItem>) {
    // The saved queue is in the order it was shuffled to, so shuffle is set before the tracks and
    // does not shuffle them again.
    shuffleModeEnabled = queue.shuffle
    setMediaItems(items, queue.index, queue.positionMs)
    repeatMode = queue.repeat
}
