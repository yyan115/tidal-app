package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.RepeatPolicy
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

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        if (shuffleModeEnabled) shuffleUpcoming() else restoreOrder()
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
    fun shuffleUpcoming() {
        val minutes = avoidRepeatMinutes()
        if (minutes <= 0) {
            reorderUpcoming(emptySet(), minutes)
            return
        }
        val shuffleOn = player.shuffleModeEnabled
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
        player.replaceMediaItems(
            first,
            count,
            RepeatPolicy.deferRecent(upcoming.shuffled(random), { it.mediaId }, recent)
        )
    }

    /**
     * Puts the queue back in the order it had before shuffle turned on. The current track keeps
     * playing. A track that was added after shuffle turned on follows the tracks that were there
     * before, except for the tracks that the listener added by hand, which keep their place right
     * after the current track.
     */
    fun restoreOrder() {
        val original = orderBeforeShuffle
        orderBeforeShuffle = emptyList()
        val count = player.mediaItemCount
        if (original.isEmpty() || count == 0) return
        log("shuffle off: original order restored")
        val positions = HashMap<String, ArrayDeque<Int>>()
        original.forEachIndexed { position, item ->
            positions.getOrPut(item.mediaId) { ArrayDeque() }.addLast(position)
        }
        val queue = player.currentTimeline.items()
        val current = player.currentMediaItemIndex
        val held = queue.subList(current + 1, current + 1 + player.leadingManual())
        val others = queue.filterIndexed { index, _ ->
            index <= current || index > current + held.size
        }
        val ranked = others.mapIndexed { index, item ->
            Triple(
                index,
                item,
                positions[item.mediaId]?.removeFirstOrNull() ?: (original.size + index)
            )
        }.sortedBy { it.third }
        val at = ranked.indexOfFirst { it.first == current }
        if (at < 0) return
        // The media session hears of both changes after the second one, and it reads the place of
        // the current track then. The part before the current track goes first, so that the queue
        // of each change is long enough to hold that place. The other way round, the session
        // stopped the app. Without a track before the current one there is nothing to replace, and
        // the player would go through the whole queue to find that out.
        if (current > 0 || at > 0) {
            player.replaceMediaItems(0, current, ranked.take(at).map { it.second })
        }
        player.replaceMediaItems(
            at + 1,
            player.mediaItemCount,
            held + ranked.drop(at + 1).map { it.second }
        )
    }
}
