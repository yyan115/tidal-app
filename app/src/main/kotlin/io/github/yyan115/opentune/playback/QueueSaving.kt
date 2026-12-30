package io.github.yyan115.opentune.playback

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.wellFormed
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import kotlin.random.Random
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
class HeldQueue(
    player: Player,
    private val before: List<MediaItem> = emptyList(),
    private val places: PlacesBeforeShuffle = PlacesBeforeShuffle()
) {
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
            repeat,
            places.of(if (shuffle) before else emptyList(), items, timeline)
        )
    }
}

/** Puts [snapshot] under the names that [SavedQueue] reads. The caller writes it. */
fun SharedPreferences.Editor.putQueue(snapshot: QueueSnapshot): SharedPreferences.Editor =
    putString("queue", snapshot.tracksJson())
        .putString("manual", snapshot.manualMarks())
        .putPlace(snapshot)
        .putBoolean("shuffle", snapshot.shuffle)
        .putInt("repeat", snapshot.repeat)
        .putString("order", snapshot.orderText())

private fun SharedPreferences.Editor.putPlace(snapshot: QueueSnapshot): SharedPreferences.Editor =
    putInt("index", snapshot.index).putLong("position", snapshot.positionMs)

/**
 * The saved queue in two files. The first one holds the songs, which are megabytes for a queue of
 * thousands of them, and Android writes a file of preferences whole at every change of it. The
 * place in the queue moves all the time while the player plays, so it has a small file of its own.
 * Both files hold the number of the queue, which is another one for each queue that is written, so
 * a place is never taken for a queue that it does not belong to. The first file holds the place at
 * the time of its own writing.
 */
class SavedQueueFiles(context: Context) {
    val songs: SharedPreferences by lazy {
        context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    }
    val place: SharedPreferences by lazy {
        context.getSharedPreferences("playback_place", Context.MODE_PRIVATE)
    }

    /** The values of the saved queue as [SavedQueue] reads them, with the newest place in it. */
    fun values(): Map<String, *> {
        val queue = songs.all
        val newest = place.all
        val number = queue[NUMBER]
        return if (number != null && newest[NUMBER] == number) queue + newest else queue
    }

    /** The songs of the saved queue as they are written, or an empty text. */
    val written: String get() = songs.getString("queue", null).orEmpty()

    /**
     * The name of the list that the queue came from, which the screen shows. It is written when a
     * list starts, so it is not with the songs, as it was in earlier versions.
     */
    var source: String
        get() = (place.getString(SOURCE, null) ?: songs.getString(SOURCE, null)).orEmpty()
        set(value) = place.edit().putString(SOURCE, value.wellFormed()).apply()

    /** The change that writes [snapshot] as a new queue. */
    fun newQueue(snapshot: QueueSnapshot): SharedPreferences.Editor =
        songs.edit().putQueue(snapshot).putLong(NUMBER, Random.nextLong())

    /** The change that writes the place in the queue that is saved already. */
    fun newPlace(snapshot: QueueSnapshot): SharedPreferences.Editor =
        place.edit().putPlace(snapshot).putLong(NUMBER, songs.getLong(NUMBER, 0))

    /**
     * Forgets the name of the list in both files, because an earlier version kept it with the
     * songs. With [songsToo] the saved songs go as well.
     */
    fun forgetSource(songsToo: Boolean) {
        place.edit().remove(SOURCE).apply()
        val change = songs.edit().remove(SOURCE)
        if (songsToo) change.remove("queue")
        change.apply()
    }

    /**
     * Takes every song out of the saved queue for which [stays] is false. The place stays on the
     * song that was current, or goes to the start of the next one that stays. A queue that cannot
     * be read goes as a whole, because nobody can say what it holds. Reading a long queue takes a
     * while, so this is not for the main thread.
     */
    fun keepOnly(log: DebugLog, stays: (Track) -> Boolean) {
        val values = values()
        if (values["queue"] == null) return
        val queue = read(values, log)
        val kept = queue?.tracks?.indices?.filter { stays(queue.tracks[it]) }.orEmpty()
        if (queue != null && kept.size == queue.tracks.size) return
        if (queue == null || kept.isEmpty()) {
            forgetSource(songsToo = true)
            return
        }
        val after = kept.indexOfFirst { it >= queue.index }
        val index = if (after < 0) kept.lastIndex else after
        val places = kept.indices.associateBy { kept[it] }
        val rest = QueueSnapshot(
            kept.map { JsonCodec.storeTrack(queue.tracks[it]) },
            kept.map { queue.manual[it] },
            index,
            if (kept[index] == queue.index) queue.positionMs else 0,
            queue.shuffle,
            queue.repeat,
            queue.order.mapNotNull(places::get)
        )
        check(newQueue(rest).commit()) { "The saved queue is not written." }
    }

    /** The ids of the songs that the saved queue holds. This is not for the main thread either. */
    fun songIds(log: DebugLog): Set<String> =
        read(values(), log)?.tracks?.mapTo(HashSet()) { it.id }.orEmpty()

    private fun read(values: Map<String, *>, log: DebugLog) = SavedQueue.read(values) { text ->
        log.readOrNull(Fault.QUEUE_UNREADABLE, "saved queue") { JsonCodec.decodeTracks(text) }
    }

    private companion object {
        const val NUMBER = "number"
        const val SOURCE = "source"
    }
}

/** Puts the saved [queue] into the player without playing. [items] holds an item for each track. */
fun Player.restore(queue: SavedQueue.Restored, items: List<MediaItem>) {
    // The saved queue is in the order it was shuffled to, so shuffle is set before the tracks and
    // does not shuffle them again.
    shuffleModeEnabled = queue.shuffle
    setMediaItems(items, queue.index, queue.positionMs)
    repeatMode = queue.repeat
}

/** The songs of [items] in the order from before shuffle that was saved with [queue]. */
fun beforeShuffle(queue: SavedQueue.Restored, items: List<MediaItem>): List<MediaItem> =
    queue.order.map(items::get)

/**
 * Writes the queue of [player] and the place in it to [files]. The service writes them and not the
 * screen, so that they are kept when the app is swiped away, and also when the service plays
 * without the app, as in a car. The functions are called on the thread of the player, which is the
 * main thread. A queue of thousands of songs is read and put into its text by [worker], so that a
 * save does no work on the main thread that grows with the queue. While only the place moves, the
 * songs are not written again.
 */
@UnstableApi
class QueueSaver(
    private val player: Player,
    private val scope: CoroutineScope,
    private val files: SavedQueueFiles,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val beforeShuffle: () -> List<MediaItem> = { emptyList() }
) {
    private var soon: Job? = null

    // Each write of the queue has a number, and a write that a later one has overtaken is dropped,
    // so that an older queue never replaces a newer one.
    private val writeLock = Any()
    private var taken = 0L
    private var written = 0L

    // The queue that the files hold, without the place in it. It is null when that is not known.
    private var saved: QueueSnapshot? = null

    private val places = PlacesBeforeShuffle()

    /** Writes the queue a moment from now, so that a burst of changes is one write. */
    fun saveSoon() {
        soon?.cancel()
        soon = scope.launch {
            delay(1_000)
            save()
        }
    }

    /**
     * Writes the queue as it is now. The items are read after this returns, and the job is over
     * when they are on the device. Null says that nothing is left to write.
     */
    @IgnorableReturnValue
    fun save(): Job? {
        val held = held()
        val number = ++taken
        if (held.isEmpty) {
            // An empty queue is written at once, because the service may stop a moment after the
            // queue was emptied.
            soon?.cancel()
            write(held, number) {
                apply()
                true
            }
            return null
        }
        // Android lets the main thread wait for a write that was handed over with apply() when
        // a screen closes, so the worker writes the file itself.
        return scope.launch(worker) { write(held, number) { commit() } }
    }

    /** Writes the queue as it is now and returns when it is on the device. */
    fun saveNow() = write(held(), ++taken) { commit() }

    private fun held() = HeldQueue(player, beforeShuffle(), places)

    /** [finish] writes a change and says whether that went well. */
    private fun write(
        held: HeldQueue,
        number: Long,
        finish: SharedPreferences.Editor.() -> Boolean
    ) {
        val snapshot = held.snapshot()
        val queue = snapshot.copy(index = 0, positionMs = 0)

        // An empty queue has no place.
        fun isSaved() = queue == saved && !held.isEmpty
        // The text of a long queue takes the longest, and nobody waits for the lock meanwhile.
        val text = if (synchronized(writeLock) { isSaved() }) null else files.newQueue(snapshot)
        synchronized(writeLock) {
            if (number <= written) return
            written = number
            val change = when {
                isSaved() -> files.newPlace(snapshot)
                else -> text ?: files.newQueue(snapshot)
            }
            // After a write that failed, the next save writes the whole queue again.
            saved = if (change.finish()) queue else null
        }
    }
}
