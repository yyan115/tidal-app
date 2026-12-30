package io.github.yyan115.opentune.playback

import android.os.Handler
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.yyan115.opentune.core.RepeatPolicy
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The shuffle of the queue. The player's own shuffle order stays the natural order, and turning
 * shuffle on reorders the queue itself, so that the queue shows what plays next and "play next" and
 * reordering do what they say. A new list that arrives while shuffle is on is put in that order
 * before the player gets it, see [newOrder], and the screen of the app sends its own lists in that
 * order, see [ordered]. [playedSince] gives the ids of the songs that played since a time, for the
 * setting that moves recent songs to the end, and [log] takes the lines of the debug log. The
 * library is read in [scope], off the main thread.
 */
@UnstableApi
class ShuffledQueue(
    private val player: Player,
    private val scope: CoroutineScope,
    private val avoidRepeatMinutes: () -> Int,
    private val playedSince: (sinceMs: Long) -> Set<String>,
    private val log: (String) -> Unit,
    private val random: Random = Random.Default
) : Player.Listener {
    /**
     * The queue as it was before shuffle turned on, so that turning it off puts the tracks back in
     * order.
     */
    private var orderBeforeShuffle: List<MediaItem> = emptyList()

    /** The queue as shuffle left it, while the order from before still waits to come back. */
    private var switchedOff: Timeline? = null

    /** The modes that shuffle was switched to while [switchedOff] waits. */
    private val switchedSince = mutableListOf<Boolean>()

    private val handler by lazy { Handler(player.applicationLooper) }

    /** The read of the recent plays that a shuffle waits for. */
    private var reading: Job? = null

    /** The answers that wait for a switch of shuffle that has not arrived. */
    private val awaited = mutableListOf<() -> Unit>()

    /** A queue on its way to the player: its first song and the order it was shuffled from. */
    private var coming: Pair<MediaItem, List<MediaItem>>? = null

    /** The order that the queue had before shuffle, which a save keeps with it. */
    val orderToComeBackTo: List<MediaItem> get() = orderBeforeShuffle

    /**
     * The queue that starts with [first] is on its way to the player, and its order from before
     * shuffle is [before]. [queueSet] takes it over.
     */
    fun comes(first: MediaItem, before: List<MediaItem>) {
        coming = first to before
    }

    /**
     * [items] as a new queue while shuffle is on: the song at [start], which the listener chose,
     * then the others in random order, with the ones that played lately at the end. Turning shuffle
     * off puts them in the order of [items] again.
     */
    suspend fun newOrder(items: List<MediaItem>, start: Int): List<MediaItem> {
        val lately = playedLately(avoidRepeatMinutes(), playedSince)
        val queue = orderOfPlay(items, { it.mediaId }, start, lately, log, random)
            .map(items::get)
        comes(queue.first(), items)
        return queue
    }

    /**
     * A new queue that the screen of the app sent in the order of shuffle, as the player gets it.
     * [places] are the places of its songs in their list, to which turning shuffle off goes back.
     * Shuffle can have been turned off while the list was on its way, and the player then gets the
     * list in its own order, at the song that was chosen, which the screen sends first.
     */
    fun ordered(
        asked: MediaSession.MediaItemsWithStartPosition,
        places: List<Int>
    ): MediaSession.MediaItemsWithStartPosition {
        val items = asked.mediaItems
        val list = items.indices.sortedBy(places::get).map(items::get)
        if (!player.shuffleModeEnabled) {
            return MediaSession.MediaItemsWithStartPosition(
                list,
                places.count { it < places.first() },
                asked.startPositionMs
            )
        }
        comes(items.first(), list)
        return asked
    }

    /**
     * The player was given [items] as its new queue. The order from before shuffle of the queue
     * that it replaces does not hold for it, and a shuffle that waits is not for it either.
     */
    fun queueSet(items: List<MediaItem>) {
        reading?.cancel()
        val next = coming?.takeIf { it.first === items.firstOrNull() }
        coming = null
        orderBeforeShuffle = next?.second.orEmpty()
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        when {
            // [finishSwitch] takes these in their order.
            switchedOff != null -> switchedSince += shuffleModeEnabled

            shuffleModeEnabled -> shuffleUpcoming()

            else -> switchOff()
        }
        awaited.forEach { it() }
        awaited.clear()
    }

    /**
     * Answers when the queue has its order for shuffle [on] and the news of it has left for the
     * controllers. The switch can still be on its way, behind a new queue that is being read.
     */
    fun whenSwitched(on: Boolean): ListenableFuture<SessionResult> {
        val answer = SettableFuture.create<SessionResult>()

        // The session tells of a new order in a message of the main thread, which it has posted
        // by the time that the order is there, so the answer is posted behind it.
        fun send() {
            handler.post { answer.set(SessionResult(SessionResult.RESULT_SUCCESS)) }
        }

        fun arrived() {
            val read = reading
            if (read == null) send() else read.invokeOnCompletion { send() }
        }
        if (player.shuffleModeEnabled == on) arrived() else awaited += ::arrived
        return answer
    }

    /**
     * Puts the tracks after the current one in random order. The tracks before it and the current
     * one stay where they are, and so do the tracks that the listener added by hand, which play
     * first in the order of adding.
     *
     * The tracks that played lately go to the end. The library is read off the main thread for
     * them, because it holds its lock during a long write. The queue is read again when the answer
     * is there, as the listener can have changed it.
     */
    fun shuffleUpcoming() = shuffleUpcoming(player.shuffleModeEnabled)

    private fun shuffleUpcoming(shuffleOn: Boolean) {
        reading?.cancel()
        // A saved queue is brought back with shuffle set before its songs, which are in their
        // order already. They must not be shuffled when the read of the recent plays is over.
        if (player.mediaItemCount == 0) {
            orderBeforeShuffle = emptyList()
            return
        }
        val minutes = avoidRepeatMinutes()
        if (minutes <= 0) {
            reorderUpcoming(Lately(minutes, emptySet()))
            return
        }
        reading = scope.launch {
            val lately = playedLately(minutes, playedSince)
            // The listener can turn shuffle off while the library is read.
            if (shuffleOn && !player.shuffleModeEnabled) return@launch
            reorderUpcoming(lately)
        }
    }

    private fun reorderUpcoming(lately: Lately) {
        orderBeforeShuffle = player.currentTimeline.items()
        val count = orderBeforeShuffle.size
        val first = player.currentMediaItemIndex + 1 + player.leadingManual()
        if (count - first < 2) return
        val upcoming = orderBeforeShuffle.subList(first, count)
        val held = first - player.currentMediaItemIndex - 1
        log(shuffleLine(upcoming.map { it.mediaId }, lately, held))
        player.changeQueue(
            orderBeforeShuffle.subList(0, first) +
                RepeatPolicy.deferRecent(upcoming.shuffled(random), { it.mediaId }, lately.ids),
            player.currentMediaItemIndex,
            orderBeforeShuffle
        )
    }

    /**
     * The order from before shuffle has to come back. It changes songs before the current one,
     * which [changeQueue] cannot do inside a call of a listener, so [finishSwitch] does it.
     */
    private fun switchOff() {
        reading?.cancel()
        if (orderBeforeShuffle.isEmpty() || player.mediaItemCount == 0) {
            orderBeforeShuffle = emptyList()
            return
        }
        switchedOff = player.currentTimeline
        // For a caller that does not call [finishSwitch]. Nothing else of the main thread runs
        // first.
        handler.postAtFrontOfQueue(::finishSwitch)
    }

    /**
     * Puts the queue back in the order it had before shuffle turned on, when shuffle has turned off
     * since the last call. The current track keeps playing. A track that was added after shuffle
     * turned on follows the tracks that were there before. A track that the listener added by hand
     * stays behind the track before it, and the ones right after the current track keep their place
     * there.
     *
     * The player of the session calls this as soon as the call that set the mode has returned, so
     * that both happen in one turn of the main thread. Switches that came meanwhile then do, one by
     * one, what each of them would have done in its turn.
     */
    fun finishSwitch() {
        val left = switchedOff ?: return
        switchedOff = null
        putBack(left)
        for (on in switchedSince) {
            if (on) shuffleUpcoming(true) else putBack(player.currentTimeline)
        }
        switchedSince.clear()
    }

    private fun putBack(left: Timeline) {
        val original = orderBeforeShuffle
        orderBeforeShuffle = emptyList()
        val queue = player.currentTimeline.items()
        // Another queue can have taken the place of this one meanwhile, which keeps its order. None
        // of its items was in the queue as shuffle left it.
        val others = player.currentTimeline !== left && areOthers(queue, left)
        if (original.isEmpty() || queue.isEmpty() || others) return
        log("shuffle off: original order restored")
        val positions = HashMap<Pair<String, Boolean>, ArrayDeque<Int>>()
        original.forEachIndexed { position, item ->
            positions.getOrPut(item.mediaId to item.isManual()) { ArrayDeque() }.addLast(position)
        }
        val current = player.currentMediaItemIndex
        val held = queue.subList(current + 1, current + 1 + player.leadingManual())
        val rest = queue.filterIndexed { index, _ ->
            index <= current || index > current + held.size
        }
        // A song that the listener added after shuffle turned on has no place in that order. It
        // stays behind the song before it, so that one that plays does not move to the end.
        var before = -1
        val ranked = rest.mapIndexed { index, item ->
            val place = positions[item.mediaId to item.isManual()]?.removeFirstOrNull()
                ?: if (item.isManual()) before else original.size + index
            before = place
            Triple(index, item, place)
        }.sortedBy { it.third }
        val at = ranked.indexOfFirst { it.first == current }
        if (at < 0) return
        player.changeQueue(
            ranked.take(at + 1).map { it.second } + held + ranked.drop(at + 1).map { it.second },
            at,
            queue
        )
    }

    private fun areOthers(queue: List<MediaItem>, left: Timeline): Boolean {
        val known = Collections.newSetFromMap(IdentityHashMap<MediaItem, Boolean>())
        known.addAll(left.items())
        return queue.none { it in known }
    }
}
