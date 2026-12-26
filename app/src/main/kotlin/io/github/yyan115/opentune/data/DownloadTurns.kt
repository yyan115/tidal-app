package io.github.yyan115.opentune.data

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** One run of the job, under the rule for the network that the job was queued with. */
class DownloadRun internal constructor(val wifiOnly: Boolean)

/**
 * Who works through the queue of downloads: the run of the job and the turn of its song. The
 * screens, the service and the worker call it from their threads, so every step is made under one
 * lock, together with what it does to the [queue]. A run ends under the lock when nothing is left,
 * so a song that is added at that moment either is seen by the run or starts a new one.
 */
internal class DownloadTurns(private val queue: Queue) {
    /** The stored queue and the job of Android. Every call is made under the lock. */
    interface Queue {
        /** The turn of the next song, or null when nothing waits or [run] may not go on. */
        fun next(run: DownloadRun): DownloadTurn?
        fun remove(trackId: String)
        fun removeWaiting()

        /** Removes what the tries of a cancelled song kept. */
        fun drop(trackId: String)

        /** No song has its turn any more. */
        fun idle()

        /** Queues a job that works through the queue, when a song waits. */
        fun startJob()
    }

    private var run: DownloadRun? = null
    private var turn: DownloadTurn? = null
    private val nudge = Channel<Unit>(Channel.CONFLATED)

    /** The song that has its turn. */
    @Synchronized
    fun current(): String? = turn?.track?.id

    /**
     * Makes sure that a job works through the queue. A job that waits for its network is replaced,
     * so that it follows the rule of now.
     */
    @Synchronized
    fun wake() {
        if (run == null) queue.startJob()
    }

    /** Ends a wait between two tries, see [pause]. */
    fun nudge() {
        nudge.trySend(Unit)
    }

    @Synchronized
    fun begin(run: DownloadRun) {
        this.run = run
    }

    /**
     * Cancels a song that waits or has its turn. It says true when the song had no turn, and what
     * its tries kept is then left to remove. A transfer that runs ends by itself and removes it.
     */
    @Synchronized
    fun cancel(trackId: String): Boolean {
        val running = turn?.takeIf { it.track.id == trackId }
        // The song leaves the queue only when the cancel is accepted, so a song that left it is
        // never saved.
        if (running?.cancel() == false) return false
        queue.remove(trackId)
        if (running != null) nudge()
        return running == null
    }

    /** Cancels every song that waits or has its turn, and gives the song that had its turn. */
    @Synchronized
    fun stopAll(): String? {
        try {
            queue.removeWaiting()
        } finally {
            turn?.also {
                it.cancel()
                nudge()
            }
        }
        return turn?.track?.id
    }

    /** The turn of the next song, or null when [of] is over. */
    @Synchronized
    fun next(of: DownloadRun): DownloadTurn? {
        finishTurn()
        // What was cancelled or switched before this turn is seen here, so it does not end a wait
        // of this turn.
        nudge.tryReceive()
        turn = queue.next(of)
        if (turn == null) {
            queue.idle()
            if (run === of) {
                run = null
                wake()
            }
        }
        return turn
    }

    /**
     * The end of [of], also when Android stopped it. Android then starts the job again by itself,
     * under the rule that it was queued with, so a job of its own is queued only when [wifiOnly]
     * gives another rule. The rule is read under the lock, so that no switch is missed.
     */
    @Synchronized
    fun end(of: DownloadRun, wifiOnly: () -> Boolean) {
        finishTurn()
        queue.idle()
        if (run === of) {
            run = null
            if (of.wifiOnly != wifiOnly()) wake()
        }
    }

    /** A song that was cancelled while it ran leaves nothing behind. */
    private fun finishTurn() {
        turn?.takeIf { it.cancelled }?.let { queue.drop(it.track.id) }
        turn = null
    }

    /** Waits for [millis], or until the turn was cancelled or a switch changed. */
    suspend fun pause(millis: Long) {
        withTimeoutOrNull(millis) { nudge.receive() }
    }
}
