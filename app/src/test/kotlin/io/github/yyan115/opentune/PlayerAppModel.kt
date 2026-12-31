package io.github.yyan115.opentune

import androidx.media3.common.Player
import io.github.yyan115.opentune.core.QueueOrder

/**
 * What the listener of [PlayerAppRunsTest] asked for, as plainly as it can be said: the songs of
 * the queue in their order, which of them was added by hand, the current one and the will to play.
 */
class PlayerAppModel {
    val ids = mutableListOf<String>()
    val manual = mutableListOf<Boolean>()
    var current = 0

    /** Whether the listener wants to hear the queue. */
    var wants = false

    /** Whether another app or a call has the sound for a while. */
    var away = false

    /** Whether the queue played to its end. */
    var ended = false

    /**
     * Whether the player stopped at a song that cannot play. It stays stopped until a press of
     * play or a move to another song while the listener wants to hear.
     */
    var stopped = false
    var shuffle = false
    var repeat = Player.REPEAT_MODE_OFF

    /** Whether the player reads its songs, which it does from the first play on. */
    var prepared = false

    /** Set when an event leaves a part of the order of the same songs to chance. */
    var orderOpen = false

    /** With [orderOpen], the songs at the start of the queue that stay where they are. */
    var head = emptyList<String>()

    /**
     * The songs that were not added by hand, in the order from before shuffle. Turning shuffle off
     * puts them back into it.
     */
    private var unshuffled: List<String>? = null

    /** With [orderOpen], the order that shuffle has just given back, or null. */
    var restores: List<String>? = null
        private set

    /** The same for the current song. */
    var placeOpen = false

    /** The same for the will to play. */
    var playOpen = false

    /** The song that the listener tapped in a list that plays shuffled, which starts it. */
    var chosen: String? = null

    val sounds get() = wants && prepared && !away && !ended && !stopped && ids.isNotEmpty()

    /**
     * Whether the current song is one that cannot play. A paused player can find that out at
     * any later event, so the place and the sound are open until it has moved on.
     */
    val onBroken get() = song in PlayerAppWorld.UNPLAYABLE

    /** The song that plays, or null without a queue. */
    val song get() = ids.getOrNull(current)

    fun open() {
        placeOpen = true
        playOpen = true
    }

    /** The player has said which order it left to chance. */
    fun orderKnown() {
        orderOpen = false
        head = emptyList()
        restores = null
    }

    /**
     * Shuffle turns on or off. On keeps the songs up to the current one and the ones added by hand
     * right after it where they are. Off brings the order from before back, and the current song
     * plays on, wherever its place is then.
     */
    fun switchShuffle() {
        shuffle = !shuffle
        orderOpen = true
        if (shuffle) {
            unshuffled = ids.filterIndexed { place, _ -> !manual[place] }
            val byHand = manual.drop(current + 1).takeWhile { it }.size
            head = ids.take(current + 1 + byHand)
        } else {
            restores = unshuffled
            unshuffled = null
            placeOpen = true
        }
    }

    /** The listener asked for sound. */
    fun play() {
        wants = true
        away = false
        ended = false
        stopped = false
        prepared = true
        land()
    }

    fun pause() {
        wants = false
        away = false
    }

    /** A song that no decoder reads is passed over, forward. */
    fun land() {
        var left = ids.size
        while (prepared && wants && onBroken && left-- > 0) {
            // Passing over asks for the sound again, also while a call has it.
            away = false
            when {
                current + 1 < ids.size -> current++

                repeat == Player.REPEAT_MODE_ALL -> current = 0

                // Nothing follows, so the player stops, and the next press tries the song again.
                else -> {
                    stopped = true
                    return
                }
            }
        }
    }

    fun next() {
        current = when {
            current + 1 < ids.size -> current + 1
            repeat == Player.REPEAT_MODE_ALL -> 0
            else -> return
        }
        moved()
    }

    fun previous() {
        current = when {
            current > 0 -> current - 1
            repeat == Player.REPEAT_MODE_ALL -> ids.lastIndex
            else -> return
        }
        moved()
    }

    /** A seek of an ended queue reads the song again, and passes over one that cannot play. */
    fun seek() {
        if (!ended) return
        ended = false
        land()
    }

    /** The listener went to another song. */
    private fun moved() {
        ended = false
        if (wants) stopped = false
        land()
    }

    fun tap(place: Int) {
        current = place
        play()
    }

    /**
     * A new list, started at [start]. With shuffle on, the chosen song comes first and nobody knows
     * the order of the others, nor where in it a song that cannot play ends up.
     */
    fun take(list: List<String>, start: Int) {
        orderKnown()
        ids.clear()
        ids +=
            if (shuffle) listOf(list[start]) + list.filterIndexed { at, _ -> at != start } else list
        manual.clear()
        manual += List(list.size) { false }
        current = if (shuffle) 0 else start
        unshuffled = list.takeIf { shuffle }
        if (shuffle) {
            orderOpen = true
            head = listOf(list[start])
            placeOpen = list.any { it in PlayerAppWorld.UNPLAYABLE }
        }
        play()
    }

    /** Stop takes the wish to play back and empties the queue. */
    fun clear() {
        ids.clear()
        manual.clear()
        current = 0
        unshuffled = null
        ended = false
        stopped = false
        prepared = false
        pause()
    }

    fun add(id: String, next: Boolean) {
        if (ids.isEmpty()) return take(listOf(id), 0)
        val at = QueueOrder.insertIndex(manual, current, next)
        ids.add(at, id)
        manual.add(at, true)
    }

    fun remove(place: Int) {
        val wasCurrent = place == current
        ids.removeAt(place)
        manual.removeAt(place)
        if (place < current) current--
        if (wasCurrent) currentLeft()
        if (ids.isEmpty()) ended = false
    }

    /**
     * The song after the current one that left takes its place. Without one the queue starts at
     * its first song, which plays with repeat of all and waits otherwise. With repeat of one song
     * nothing follows the one that left, and the queue waits at its first song.
     */
    private fun currentLeft() {
        val one = repeat == Player.REPEAT_MODE_ONE
        val runsOut = one || (current >= ids.size && repeat != Player.REPEAT_MODE_ALL)
        if (one || current >= ids.size) current = 0
        ended = runsOut && prepared && ids.isNotEmpty()
        if (!ended) land()
    }

    fun move(from: Int, to: Int) {
        ids.add(to, ids.removeAt(from))
        manual.add(to, manual.removeAt(from))
        current = when {
            current == from -> to
            from < current && to >= current -> current - 1
            from > current && to <= current -> current + 1
            else -> current
        }
    }

    /**
     * Takes out the songs for which [gone] holds, as a sign-out does. Playback pauses when the
     * current song is one of them.
     */
    fun drop(gone: (String) -> Boolean) {
        val goes = song?.let(gone) == true
        if (goes) pause()
        val before = ids.take(current).count(gone)
        for (place in ids.indices.reversed()) {
            if (gone(ids[place])) {
                ids.removeAt(place)
                manual.removeAt(place)
            }
        }
        current -= before
        if (goes) currentLeft()
        if (ids.isEmpty()) ended = false
        current = current.coerceIn(0, maxOf(ids.lastIndex, 0))
    }

    /** The end of the current song is reached while it plays. */
    fun songEnds() {
        if (repeat == Player.REPEAT_MODE_ONE) return
        if (current + 1 < ids.size || repeat == Player.REPEAT_MODE_ALL) next() else ended = true
    }
}
