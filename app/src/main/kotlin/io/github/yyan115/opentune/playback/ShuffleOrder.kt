package io.github.yyan115.opentune.playback

import android.database.sqlite.SQLiteException
import io.github.yyan115.opentune.core.PresentSongs
import io.github.yyan115.opentune.core.RepeatPolicy
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The songs that Avoid repeats moves to the end of a shuffle: those of the last [minutes]. */
class Lately(val minutes: Int, val ids: Set<String>)

/**
 * Reads with [playedSince] the songs that played in the last [minutes], and none for zero, which is
 * the setting when it is off. The library is read off the main thread, because it holds its lock
 * during a long write. While it cannot be read, no song counts as one that played lately, so that
 * the music goes on.
 */
suspend fun playedLately(minutes: Int, playedSince: (sinceMs: Long) -> Set<String>): Lately {
    if (minutes <= 0) return Lately(minutes, emptySet())
    val ids = withContext(Dispatchers.IO) {
        try {
            playedSince(System.currentTimeMillis() - minutes * 60_000L)
        } catch (unreadable: SQLiteException) {
            //noinspection SilentCatch: the library writes that it cannot be read, and tells it
            android.util.Log.w("OpenTune", "Avoid repeats: the library cannot be read", unreadable)
            emptySet()
        }
    }
    return Lately(minutes, ids)
}

/**
 * The places of the songs of a new list in their order of play while shuffle is on: [start], which
 * the listener chose, then the others in random order, with the ones that played [lately] at the
 * end. [id] names a song of [list], and [log] gets the line of the debug log. A long list is read
 * off the main thread.
 */
suspend fun <T> orderOfPlay(
    list: List<T>,
    id: (T) -> String,
    start: Int,
    lately: Lately,
    log: (String) -> Unit,
    random: Random = Random.Default
): List<Int> {
    val (order, line) = withContext(Dispatchers.Default) {
        val others = list.indices.filter { it != start }.shuffled(random)
        val order = listOf(start) + RepeatPolicy.deferRecent(others, { id(list[it]) }, lately.ids)
        order to shuffleLine(order.drop(1).map { id(list[it]) }, lately)
    }
    log(line)
    return order
}

/** [orderOfPlay] for the songs of [list], with its line in [log]. */
suspend fun orderOfPlay(list: PresentSongs, lately: Lately, log: DebugLog): List<Int> =
    orderOfPlay(list.songs, Track::id, list.start, lately, { log.add(Category.QUEUE, it) })

/**
 * The line of the debug log for a shuffle of the [upcoming] songs, behind [held] that kept their
 * place.
 */
fun shuffleLine(upcoming: List<String>, lately: Lately, held: Int = 0): String =
    "shuffle: ${upcoming.size} upcoming songs reordered" +
        (if (held > 0) ", $held added by hand kept first" else "") + (
            if (lately.minutes > 0) {
                ", ${upcoming.count { it in lately.ids }} played in the last " +
                    "${lately.minutes} min moved to end"
            } else {
                ""
            }
            )
