package io.github.yyan115.opentune.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * The most places of songs that the player library may move for a change that is made where it
 * stands, however short the queue is. A place takes about ten nanoseconds, so this many take about
 * a millisecond.
 */
const val MAX_PLACES_MOVED = 100_000L

/**
 * When songs only leave a longer queue, this many places may be moved for each song that stays.
 * Making a song anew for the player takes several times as long as that, so a few songs leave a
 * long queue where they stand.
 */
const val MAX_PLACES_MOVED_PER_SONG = 100L

/**
 * The most groups of songs that leave a long queue one group after another. Every call has a price
 * that grows with the queue, about 36 milliseconds with ten thousand songs. The one change that
 * replaces all songs behind the first of them has cost up to 160, so five groups leave with that.
 */
const val MAX_GROUPS_ALONE = 4

/** The songs from [from] to before [to] of a queue, which [items] take the place of. */
private class Span(val from: Int, val to: Int, val items: List<MediaItem>) {
    /** The places that the player library moves for this change, with [behind] songs after it. */
    fun placesMoved(behind: Int) =
        items.size.toLong() * behind + (to - from).toLong() * (items.size + behind)
}

/**
 * Gives the player [queue] in place of the queue that it holds. The song that plays is at [at] of
 * [queue] and is not taken out, so that it plays on. Songs that stay as they are at both ends of
 * what lies before and after it are not touched.
 *
 * The player library keeps the place of every song, and it corrects the places of all songs behind
 * a change one by one, once for each song that it takes out or puts in. A new order of ten thousand
 * songs in one change moved places a hundred million times on the thread that feeds the sound. A
 * change that would move more places than [MAX_PLACES_MOVED] allows, or for songs that only leave
 * [MAX_PLACES_MOVED_PER_SONG] for each song, is made in calls that never have more than two songs
 * behind what they change:
 *
 * 1. The new next song takes the place of all songs after the current one, in one call.
 * 2. The songs before the current one change, the first of the new ones ahead of the others.
 * 3. The other songs are added at the end.
 *
 * So the song behind the current one is the new next song from the first call on, and the current
 * song is never the last one for a moment unless it ends as the last one. All calls are made in the
 * same turn of the main thread.
 *
 * [old] is the queue that the player holds, for a caller that has read it already.
 *
 * A call from a listener of the player must not change the songs before the current one. The media
 * session hears of every call when the call of the listeners has ended, reads the place of the
 * current song then, and stops the app when the queue of an earlier call does not hold that place.
 */
@UnstableApi
fun Player.changeQueue(
    queue: List<MediaItem>,
    at: Int,
    old: List<MediaItem> = currentTimeline.items()
) {
    val current = currentMediaItemIndex
    fun unchanged(most: Int, same: (Int) -> Boolean) = (0 until most).takeWhile(same).count()
    val beforeMost = minOf(current, at)
    val head = unchanged(beforeMost) { old[it] === queue[it] }
    val headEnd = unchanged(beforeMost - head) { old[current - 1 - it] === queue[at - 1 - it] }
    val afterMost = minOf(old.size - current, queue.size - at) - 1
    val tail = unchanged(afterMost) { old[current + 1 + it] === queue[at + 1 + it] }
    val tailEnd = unchanged(afterMost - tail) {
        old[old.lastIndex - it] === queue[queue.lastIndex - it]
    }
    val before = Span(head, current - headEnd, queue.subList(head, at - headEnd))
    val after = Span(
        current + 1 + tail,
        old.size - tailEnd,
        queue.subList(at + 1 + tail, queue.size - tailEnd)
    )
    val moved = before.placesMoved(old.size - before.to) + after.placesMoved(tailEnd)
    // Songs that only leave can do so where they stand for longer. Songs in a new order are all
    // made anew either way.
    val onlyLeave = before.items.isEmpty() && after.items.isEmpty()
    if (moved <= MAX_PLACES_MOVED ||
        (onlyLeave && moved <= MAX_PLACES_MOVED_PER_SONG * queue.size)
    ) {
        // The songs after the current one change first, so that the next song is right at once.
        replace(after.from, after.to, after.items)
        replace(before.from, before.to, before.items)
        return
    }
    val beforeStays = head == current && current == at
    // Songs right after the current one that stay as they are. Behind songs that change before the
    // current one only the next song stays, so that few songs stand behind them.
    val stay = if (beforeStays) tail else minOf(tail, 1)
    var rest = queue.subList(at + 1 + stay, queue.size)
    // The new next song takes the place of all songs after the current one. The player library
    // puts it in before it takes the others out, so the current song is never the last one.
    val next = if (stay == 0) rest.take(1) else emptyList()
    replace(current + 1 + stay, old.size, next)
    rest = rest.drop(next.size)
    if (!beforeStays) {
        // The first song goes in ahead of the others, so that the queue starts with it at once,
        // which is the next song at the end of a queue that repeats.
        val others = queue.subList(head, at)
        replace(head, current, others.take(1))
        replace(head + 1, head + 1, others.drop(1))
    }
    replace(mediaItemCount, mediaItemCount, rest)
}

/** Puts [items] in place of the songs from [from] to before [to], in the one change that fits. */
private fun Player.replace(from: Int, to: Int, items: List<MediaItem>) {
    when {
        items.isNotEmpty() && from < to -> replaceMediaItems(from, to, items)
        items.isNotEmpty() -> addMediaItems(from, items)
        from < to -> removeMediaItems(from, to)
    }
}

/**
 * Takes the songs that [goes] names by their place out of the queue, except for the song that
 * plays, which stays. Returns the place of that song afterwards. A call from a listener of the
 * player must name no song before the current one, see [changeQueue].
 */
@UnstableApi
fun Player.removeBesideCurrent(goes: (place: Int, item: MediaItem) -> Boolean): Int {
    val current = currentMediaItemIndex
    val items = currentTimeline.items()
    var before = 0
    // The songs that leave, in groups that stand together.
    val groups = mutableListOf<IntRange>()
    val kept = items.filterIndexed { place, item ->
        val stays = place == current || !goes(place, item)
        if (stays && place < current) before++
        if (!stays) {
            val last = groups.lastOrNull()?.takeIf { it.last == place - 1 }
            if (last != null) groups.removeAt(groups.lastIndex)
            groups += (last?.first ?: place)..place
        }
        stays
    }
    val moved = groups.sumOf { (it.last - it.first + 1L) * (items.size - 1 - it.last) }
    val alone = groups.size in 2..MAX_GROUPS_ALONE && moved <= MAX_PLACES_MOVED_PER_SONG * kept.size
    when {
        groups.isEmpty() -> Unit

        // In a short queue all of it is one change, which is the least work for everyone.
        alone && (groups.last().last - groups[0].first) * items.size.toLong() > MAX_PLACES_MOVED ->
            removeGroups(groups, current + 1)

        else -> changeQueue(kept, before, items)
    }
    return before
}

/**
 * Takes [groups] of songs out where they stand. The one with the song at [next] goes first, so that
 * the next song is right at once. The others go from the end on, so that their places stay.
 */
private fun Player.removeGroups(groups: List<IntRange>, next: Int) {
    val (first, others) = groups.partition { next in it }
    val gone = first.sumOf { it.last - it.first + 1 }
    for (group in first) removeMediaItems(group.first, group.last + 1)
    for (group in others.reversed()) {
        val shift = if (group.first > next) gone else 0
        removeMediaItems(group.first - shift, group.last + 1 - shift)
    }
}

/**
 * Takes out the song that [removeBesideCurrent] left at [place] because it played, if [goes] names
 * it, and the next one plays. The player can have gone on to another song meanwhile, which leaves
 * as well if [goes] names it.
 */
fun Player.removeLeftCurrent(place: Int, goes: (MediaItem) -> Boolean) {
    if (place < mediaItemCount && goes(getMediaItemAt(place))) removeMediaItem(place)
    if (currentMediaItem?.let(goes) == true) removeMediaItem(currentMediaItemIndex)
}

/** Takes every place of the song [mediaId] out of the queue. The next song plays if it played. */
@UnstableApi
fun Player.removeSong(mediaId: String) = removeSongs(setOf(mediaId))

/** Takes every place of the songs [mediaIds] out of the queue, as [removeSong] does for one. */
@UnstableApi
fun Player.removeSongs(mediaIds: Set<String>) {
    val place = removeBesideCurrent { _, item -> item.mediaId in mediaIds }
    removeLeftCurrent(place) { it.mediaId in mediaIds }
}

/** The arguments of [PlaybackCommands.RemoveSongs] for the songs [mediaIds]. */
@UnstableApi
fun removeSongsArgs(mediaIds: Collection<String>) = Bundle().apply {
    putStringArray(PlaybackCommands.ARG_SONGS, mediaIds.toTypedArray())
}
