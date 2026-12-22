package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.Track

/**
 * The turn of one song in the queue of downloads. [cancelled] is true once the listener cancelled
 * it, and the transfer then stops. A screen cancels the turn and the worker commits it, each on a
 * thread of its own. [report] takes the percent that the transfer has reached.
 */
class DownloadTurn(val track: Track, private val report: (Int) -> Unit) {
    @Volatile var cancelled = false
        private set
    private var committed = false

    /** Stops a transfer that waits for data. It is set while one runs. */
    @Volatile var interrupt: (() -> Unit)? = null

    /**
     * Cancels the turn. A song whose file is complete is saved at once and cannot be cancelled any
     * more, which this says with false.
     */
    @Synchronized
    internal fun cancel(): Boolean {
        if (committed) return false
        cancelled = true
        interrupt?.invoke()
        return true
    }

    /**
     * The step before the song is saved. It says false when the listener cancelled before, and from
     * then on a cancel is refused.
     */
    @Synchronized
    fun commit(): Boolean {
        if (cancelled) return false
        committed = true
        return true
    }

    fun progress(percent: Int) = report(percent)
}
