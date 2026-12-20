package io.github.yyan115.opentune.core

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs the taps on the switches of the library, such as Follow on an artist or the heart of a
 * song. A change of the account takes a while, and a second tap that arrives meanwhile must not
 * read the state of the switch before the first tap finished: both would then make the same change,
 * and the list would hold the item twice. Taps on one switch therefore run one after the other, and
 * each one reads the state when its turn comes. Taps on other switches do not wait.
 */
class Switches {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /**
     * Turns the switch named [key] over. [saved] tells the state of the switch, and it is read when
     * the tap has its turn. [change] gets the state that the switch takes and carries out the
     * change, and its result is the result of the tap.
     */
    suspend fun <T> flip(key: String, saved: () -> Boolean, change: suspend (Boolean) -> T): T =
        locks.computeIfAbsent(key) { Mutex() }.withLock { change(!saved()) }
}

/**
 * The list with [item] in front when it is [saved], and without it otherwise. A list never holds
 * an item twice, because a screen that keys its rows by the id of the item stops when two rows
 * have the same id.
 */
fun <T> List<T>.withSaved(item: T, saved: Boolean, id: (T) -> String): List<T> {
    val others = filterNot { id(it) == id(item) }
    return if (saved) listOf(item) + others else others
}
