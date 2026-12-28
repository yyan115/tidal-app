package io.github.yyan115.opentune.playback

import android.os.Handler
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.RepeatPolicy
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The shuffle of the queue. The player's own shuffle order stays the natural order, and turning
 * shuffle on reorders the queue itself, so that the queue shows what plays next and "play next" and
 * reordering do what they say. [playedSince] gives the ids of the songs that played since a time,
 * for the setting that moves recent songs to the end, and [log] takes the lines of the debug log.
 * The library is read in [scope], off the main thread.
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

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        when {
            // [finishSwitch] takes these in their order.
            switchedOff != null -> switchedSince += shuffleModeEnabled

            shuffleModeEnabled -> shuffleUpcoming()

            else -> switchOff()
        }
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
        val minutes = avoidRepeatMinutes()
        if (minutes <= 0) {
            reorderUpcoming(emptySet(), minutes)
            return
        }
        scope.launch {
            val recent = withContext(Dispatchers.IO) {
                playedSince(System.currentTimeMillis() - minutes * 60_000L)
            }
            // The listener can turn shuffle off while the library is read.
            if (shuffleOn && !player.shuffleModeEnabled) return@launch
            reorderUpcoming(recent, minutes)
        }
    }

    private fun reorderUpcoming(recent: Set<String>, minutes: Int) {
        orderBeforeShuffle = player.currentTimeline.items()
        val count = orderBeforeShuffle.size
        val first = player.currentMediaItemIndex + 1 + player.leadingManual()
        if (count - first < 2) return
        val upcoming = orderBeforeShuffle.subList(first, count)
        val held = first - player.currentMediaItemIndex - 1
        log(
            "shuffle: ${upcoming.size} upcoming songs reordered" +
                (if (held > 0) ", $held added by hand kept first" else "") + (
                    if (minutes > 0) {
                        ", ${upcoming.count {
                            it.mediaId in recent
                        }} played in the last $minutes min moved to end"
                    } else {
                        ""
                    }
                    )
        )
        player.changeQueue(
            orderBeforeShuffle.subList(0, first) +
                RepeatPolicy.deferRecent(upcoming.shuffled(random), { it.mediaId }, recent),
            player.currentMediaItemIndex,
            orderBeforeShuffle
        )
    }

    /**
     * The order from before shuffle has to come back. It changes songs before the current one,
     * which [changeQueue] cannot do inside a call of a listener, so [finishSwitch] does it.
     */
    private fun switchOff() {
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
     * turned on follows the tracks that were there before, except for the tracks that the listener
     * added by hand, which keep their place right after the current track.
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
        val positions = HashMap<String, ArrayDeque<Int>>()
        original.forEachIndexed { position, item ->
            positions.getOrPut(item.mediaId) { ArrayDeque() }.addLast(position)
        }
        val current = player.currentMediaItemIndex
        val held = queue.subList(current + 1, current + 1 + player.leadingManual())
        val rest = queue.filterIndexed { index, _ ->
            index <= current || index > current + held.size
        }
        val ranked = rest.mapIndexed { index, item ->
            Triple(
                index,
                item,
                positions[item.mediaId]?.removeFirstOrNull() ?: (original.size + index)
            )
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
