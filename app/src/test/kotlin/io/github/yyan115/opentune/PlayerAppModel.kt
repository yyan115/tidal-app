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
    var shuffle = false
    var repeat = Player.REPEAT_MODE_OFF

    /** Whether the player reads its songs, which it does from the first play on. */
    var prepared = false

    /** Set when an event leaves the order of the same songs to chance, such as a shuffle. */
    var orderOpen = false

    /** The same for the current song. */
    var placeOpen = false

    /** The same for the will to play. */
    var playOpen = false

    /** The song that the listener tapped in a list that plays shuffled, which starts it. */
    var chosen: String? = null

    val sounds get() = wants && prepared && !away && !ended && ids.isNotEmpty()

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

    /** The listener asked for sound. */
    fun play() {
        wants = true
        away = false
        ended = false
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
            if (away) playOpen = true
            when {
                current + 1 < ids.size -> current++

                repeat == Player.REPEAT_MODE_ALL -> current = 0

                // Nothing follows, so the player stops.
                else -> return open()
            }
        }
    }

    fun next() {
        current = when {
            current + 1 < ids.size -> current + 1
            repeat == Player.REPEAT_MODE_ALL -> 0
            else -> return
        }
        ended = false
        land()
    }

    fun previous() {
        current = when {
            current > 0 -> current - 1
            repeat == Player.REPEAT_MODE_ALL -> ids.lastIndex
            else -> return
        }
        ended = false
        land()
    }

    fun tap(place: Int) {
        current = place
        play()
    }

    fun take(list: List<String>, start: Int) {
        ids.clear()
        ids += list
        manual.clear()
        manual += List(list.size) { false }
        current = start
        play()
    }

    fun clear() {
        ids.clear()
        manual.clear()
        current = 0
        ended = false
        playOpen = true
    }

    fun add(id: String, next: Boolean) {
        if (ids.isEmpty()) return take(listOf(id), 0)
        val at = QueueOrder.insertIndex(manual, current, next)
        ids.add(at, id)
        manual.add(at, true)
    }

    fun remove(place: Int) {
        // What plays after the current song left is a matter of the player.
        if (place == current) open()
        ids.removeAt(place)
        manual.removeAt(place)
        if (place < current) current--
        current = current.coerceIn(0, maxOf(ids.lastIndex, 0))
        if (ids.isEmpty()) ended = false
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

    /** Takes out the songs for which [gone] holds, as a sign-out does. */
    fun drop(gone: (String) -> Boolean) {
        if (song?.let(gone) == true) open()
        val before = ids.take(current).count(gone)
        for (place in ids.indices.reversed()) {
            if (gone(ids[place])) {
                ids.removeAt(place)
                manual.removeAt(place)
            }
        }
        current = (current - before).coerceIn(0, maxOf(ids.lastIndex, 0))
    }

    /** The end of the current song is reached while it plays. */
    fun songEnds() {
        if (repeat == Player.REPEAT_MODE_ONE) return
        if (current + 1 < ids.size || repeat == Player.REPEAT_MODE_ALL) next() else ended = true
    }
}
