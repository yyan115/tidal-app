package io.github.yyan115.opentune.playback

import android.content.SharedPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.SavedQueue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The items of a queue in their order. A timeline never changes, so any thread can read it. */
@UnstableApi
fun Timeline.items(): List<MediaItem> {
    val window = Timeline.Window()
    return List(windowCount) { getWindow(it, window).mediaItem }
}

/**
 * The queue of a player at one moment, with the place in it. Only the thread of the player can take
 * it, and taking it reads no item, so it costs the same for a queue of any length. Any thread can
 * read the items afterwards, with [snapshot].
 */
@UnstableApi
class HeldQueue(player: Player) {
    private val timeline = player.currentTimeline
    private val index = player.currentMediaItemIndex.coerceAtLeast(0)
    private val positionMs = player.currentPosition.coerceAtLeast(0)
    private val shuffle = player.shuffleModeEnabled
    private val repeat = player.repeatMode

    val isEmpty: Boolean get() = timeline.isEmpty

    /** The queue as it is written to the device. */
    fun snapshot(): QueueSnapshot {
        val items = timeline.items()
        return QueueSnapshot(
            items.map { it.songRecord ?: "{}" },
            items.map { it.isManual() },
            index,
            positionMs,
            shuffle,
            repeat
        )
    }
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

/**
 * Writes the queue of [player] and the place in it to [preferences]. The service writes them and
 * not the screen, so that they are kept when the app is swiped away, and also when the service
 * plays without the app, as in a car. The functions are called on the thread of the player, which
 * is the main thread. A queue of thousands of songs is read and put into its text by [worker], so
 * that a save does no work on the main thread that grows with the queue.
 */
@UnstableApi
class QueueSaver(
    private val player: Player,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    preferences: () -> SharedPreferences
) {
    private val preferences by lazy(preferences)
    private var soon: Job? = null

    // Each write of the queue has a number, and a write that a later one has overtaken is dropped,
    // so that an older queue never replaces a newer one.
    private val writeLock = Any()
    private var taken = 0L
    private var written = 0L

    /** Writes the queue a moment from now, so that a burst of changes is one write. */
    fun saveSoon() {
        soon?.cancel()
        soon = scope.launch {
            delay(1_000)
            save()
        }
    }

    /** Writes the queue as it is now. The items are read after this returns. */
    fun save() {
        val held = HeldQueue(player)
        val number = ++taken
        if (held.isEmpty) {
            // An empty queue is written at once, because the service may stop a moment after the
            // queue was emptied.
            soon?.cancel()
            write(held, number) { apply() }
        } else {
            scope.launch(worker) { write(held, number) { apply() } }
        }
    }

    /** Writes the queue as it is now and returns when it is on the device. */
    fun saveNow() = write(HeldQueue(player), ++taken) { commit() }

    private fun write(held: HeldQueue, number: Long, finish: SharedPreferences.Editor.() -> Unit) {
        // The text of a long queue takes the longest, and nobody waits for the lock meanwhile.
        val editor = preferences.edit().putQueue(held.snapshot())
        synchronized(writeLock) {
            if (number > written) {
                written = number
                editor.finish()
            }
        }
    }
}
