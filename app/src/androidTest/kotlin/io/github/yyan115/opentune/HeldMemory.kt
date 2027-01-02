package io.github.yyan115.opentune

/**
 * What the app holds on the Java heap, as the checks of its memory read it. Android counts all that
 * is made while it collects as held, so one reading can be far too high while the app builds its
 * lists anew. The lowest of three readings in a row is what the app holds.
 * DeviceTestChecksRulesTest refuses a reading of the heap in another place.
 */
class HeldMemory(private val reading: () -> Long = ::afterACollection) {
    private val last = ArrayDeque<Long>()

    /** The highest single reading so far, for the log. */
    var highestReading = 0L
        private set

    /** Reads once, and gives the lowest of the last three readings. */
    fun next(): Long {
        val now = reading()
        highestReading = maxOf(highestReading, now)
        last.addLast(now)
        if (last.size > IN_A_ROW) last.removeFirst()
        return last.min()
    }

    /** The lowest of three readings now, for the value before the work. */
    fun now(): Long {
        repeat(IN_A_ROW - 1) { val _ = next() }
        return next()
    }

    companion object {
        private const val IN_A_ROW = 3

        /** One reading, for a check that takes the lowest of its own readings. */
        fun afterACollection(): Long {
            Runtime.getRuntime().gc()
            return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        }
    }
}
