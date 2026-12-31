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
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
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

    // A queue that has played to its end starts its last song again. A queue that is restored at
    // the end of a song would end at the first press of play, without a sound.
    private val positionMs =
        if (player.playbackState ==
            Player.STATE_ENDED
        ) {
            0
        } else {
            player.currentPosition.coerceAtLeast(0)
        }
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
            places.of(if (shuffle) before else emptyList(), items, timeline),
            items.map { it.isSimilar() }
        )
    }
}

/** Puts [snapshot] under the names that [SavedQueue] reads. The caller writes it. */
fun SharedPreferences.Editor.putQueue(snapshot: QueueSnapshot): SharedPreferences.Editor =
    putString("queue", snapshot.tracksJson())
        .putString("manual", snapshot.manualMarks())
        .putString("similar", snapshot.similarMarks())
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

    /**
     * The values of the saved queue as [SavedQueue] reads them, with the newest place in it. An
     * earlier version writes its queue and place into the file of the songs alone, and the place
     * beside it is then from before. So the place is taken only while that file holds what it held
     * when the place was written.
     */
    fun values(): Map<String, *> {
        val queue = songs.all
        val newest = place.all
        val number = queue[NUMBER]
        val belongs = number != null && newest[NUMBER] == number &&
            newest[BESIDE] == beside().wellFormed()
        return if (belongs) queue + newest else queue
    }

    private fun beside() =
        "${songs.getInt("index", -1)}:${songs.getLong("position", -1)}:${written.length}"

    /** Whether an earlier version wrote the songs, which gave a queue no number. */
    val fromAnEarlierVersion: Boolean get() = !songs.contains(NUMBER)

    /** The number of the queue that is saved, or null when no songs are saved. */
    val number: Long? get() = if (songs.contains("queue")) songs.getLong(NUMBER, 0) else null

    /** The songs of the saved queue as they are written, or an empty text. */
    val written: String get() = songs.getString("queue", null).orEmpty()

    /**
     * The name of the list that the queue came from, which the screen shows. It is written when a
     * list starts, so it is not with the songs, as it was in earlier versions.
     */
    var source: String
        get() {
            // A name in the file of the songs that changed since the last list of this version
            // was written there later, by an earlier version.
            val earlier = songs.getString(SOURCE, null)
                ?.takeIf { it.wellFormed() != place.getString(SOURCE_BESIDE, null) }
            return (earlier ?: place.getString(SOURCE, null)).orEmpty()
        }
        set(value) = place.edit()
            .putString(SOURCE, value.wellFormed())
            .putString(SOURCE_BESIDE, songs.getString(SOURCE, null)?.wellFormed())
            .apply()

    /** The change that writes [snapshot] as a new queue. */
    fun newQueue(snapshot: QueueSnapshot): SharedPreferences.Editor =
        songs.edit().putQueue(snapshot).putLong(NUMBER, Random.nextLong())

    /** The change that writes the place in the queue that is saved already. */
    fun newPlace(snapshot: QueueSnapshot): SharedPreferences.Editor =
        place.edit().putPlace(snapshot).putLong(NUMBER, songs.getLong(NUMBER, 0))
            .putString(BESIDE, beside().wellFormed())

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
            queue.order.mapNotNull(places::get),
            kept.map { queue.similar[it] }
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

        /** What the file of the songs held when the place was written, see [values]. */
        const val BESIDE = "beside"

        /** The name that the file of the songs held when [source] was written. */
        const val SOURCE_BESIDE = "sourceBeside"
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
    /** Carries a write on when [scope] ends with the service. */
    private val lasting: CoroutineScope = scope,
    private val beforeShuffle: () -> List<MediaItem> = { emptyList() }
) {
    private var soon: Job? = null

    // Each write of the queue has a number, and a write that a later one has overtaken is dropped,
    // so that an older queue never replaces a newer one.
    private val writeLock = ReentrantLock()
    private var taken = 0L
    private var written = 0L

    // The queue that the files hold, without the place in it, and the number that it was written
    // with. It is null when that is not known.
    private var saved: QueueSnapshot? = null
    private var savedNumber: Long? = null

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
            soon?.cancel()
            return writeEmpty(held, number)
        }
        // Android lets the main thread wait for a write that was handed over with apply() when
        // a screen closes, so the worker writes the file itself.
        return scope.launch(worker) { write(held, number) { commit() } }
    }

    /**
     * Writes an empty queue at once, because the service may stop a moment after the queue was
     * emptied. While the songs of an earlier queue are on their way to the device, the worker
     * writes it behind them, so that the main thread does not wait for the device.
     */
    private fun writeEmpty(held: HeldQueue, number: Long): Job? {
        if (!writeLock.tryLock()) {
            return lasting.launch(worker) { write(held, number) { commit() } }
        }
        try {
            write(held, number) {
                apply()
                true
            }
        } finally {
            writeLock.unlock()
        }
        return null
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

        // An empty queue has no place. A sign-out can take the songs out of the file, which the
        // number of the file then shows.
        fun isSaved() = queue == saved && !held.isEmpty && files.number == savedNumber
        // The text of a long queue takes the longest, and nobody waits for the lock meanwhile.
        val text = if (writeLock.withLock { isSaved() }) null else files.newQueue(snapshot)
        writeLock.withLock {
            if (number <= written) return
            written = number
            val change = when {
                isSaved() -> files.newPlace(snapshot)
                else -> text ?: files.newQueue(snapshot)
            }
            // After a write that failed, the next save writes the whole queue again.
            saved = if (change.finish()) queue else null
            savedNumber = files.number
        }
    }
}
