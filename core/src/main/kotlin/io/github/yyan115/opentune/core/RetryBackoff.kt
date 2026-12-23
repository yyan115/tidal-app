package io.github.yyan115.opentune.core

import kotlin.random.Random

/**
 * The waits between the tries after a failure that can pass, such as a lost connection or a server
 * that is busy. Each try waits longer than the one before, and after the last of [times] there is
 * no further try.
 *
 * Every wait has a random part. An outage of a server ends for every phone at the same moment, and
 * phones with the same waits would all come back together and put the server down again. A wait
 * takes between half of its time and one and a half times of it, so that the tries together last
 * as long as before.
 */
class RetryBackoff(
    private val times: List<Long> = DEFAULT_WAITS,
    private val random: Random = Random.Default
) {
    private var attempt = 0

    /**
     * The wait in milliseconds before the next try, or null when every try is used. [asked] is the
     * wait that the server asked for with its answer, if it named one.
     */
    fun next(asked: Long? = null): Long? = times.getOrNull(attempt)?.let {
        attempt++
        wait(it, asked, random)
    }

    /**
     * Playback resumed, the track changed or the connection returned, so the next failure starts
     * with the shortest wait.
     */
    fun reset() {
        attempt = 0
    }

    companion object {
        val DEFAULT_WAITS =
            listOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L, 30_000L, 30_000L)

        /**
         * The longest wait of a server that is followed. A server can name hours, and a listener
         * who waits for a song would take the app for broken.
         */
        const val LONGEST_ASKED_MS = 120_000L

        /**
         * A wait of about [time] milliseconds. It is never shorter than [asked], up to
         * [LONGEST_ASKED_MS]. A server names the same wait to every phone, so the random part comes
         * on top of it.
         */
        fun wait(time: Long, asked: Long?, random: Random = Random.Default): Long {
            val part = random.nextLong(time + 1)
            val own = time / 2 + part
            if (asked == null) return own
            return maxOf(own, asked.coerceAtMost(LONGEST_ASKED_MS) + part / 2)
        }
    }
}
