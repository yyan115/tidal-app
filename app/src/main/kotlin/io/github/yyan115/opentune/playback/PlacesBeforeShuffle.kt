package io.github.yyan115.opentune.playback

import androidx.media3.common.MediaItem

private const val NONE = -1

/**
 * Where the songs of the order from before shuffle stand in the queue, which a save writes with the
 * queue. The last answer is kept, because the place in the queue is saved again and again while the
 * songs stay the same. Any thread can ask.
 */
class PlacesBeforeShuffle {
    private class Answer(
        val before: List<MediaItem>,
        val queue: Any,
        val items: List<MediaItem>,
        val places: List<Int>
    )

    @Volatile
    private var last: Answer? = null

    /**
     * The places in [items] of the songs of [before], without the songs that have left it.
     * [items] are the songs of [queue], which never changes, such as a timeline of the player, so
     * the same queue needs no look at its songs.
     */
    fun of(before: List<MediaItem>, items: List<MediaItem>, queue: Any = items): List<Int> {
        if (before.isEmpty()) {
            last = null
            return emptyList()
        }
        val known = last
        val isKnown = known != null && known.before === before &&
            (known.queue === queue || sameObjects(known.items, items))
        val places = if (isKnown) known.places else placesOf(before, items)
        last = Answer(before, queue, items, places)
        return places
    }

    private fun sameObjects(one: List<MediaItem>, other: List<MediaItem>): Boolean {
        if (one.size != other.size) return false
        var at = 0
        while (at < one.size && one[at] === other[at]) at++
        return at == one.size
    }

    /**
     * The first copy of a song in [before] takes the first place of that song in [items], the
     * second copy the second one, as turning shuffle off does. A song is told apart by its id and
     * by whether it was added by hand, because one that the player resolved is another object.
     * [next] chains the places of one id, so that a queue of thousands needs one map and no list
     * for each song.
     */
    private fun placesOf(before: List<MediaItem>, items: List<MediaItem>): List<Int> {
        val first = HashMap<String, Int>(items.size * 2)
        val next = IntArray(items.size)
        for (place in items.indices.reversed()) {
            next[place] = first.put(items[place].mediaId, place) ?: NONE
        }
        val places = ArrayList<Int>(before.size)
        for (song in before) {
            val manual = song.isManual()
            var place = first[song.mediaId] ?: NONE
            var last = NONE
            for (round in items.indices) {
                if (place == NONE || items[place].isManual() == manual) break
                last = place
                place = next[place]
            }
            if (place == NONE) continue
            places.add(place)
            if (last == NONE) first[song.mediaId] = next[place] else next[last] = next[place]
        }
        return places
    }
}
