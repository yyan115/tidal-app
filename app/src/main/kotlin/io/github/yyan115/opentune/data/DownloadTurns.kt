package io.github.yyan115.opentune.data

import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One run of [job], under the rule for the network that the job was queued with. It is [held] while
 * the queue stood still before it and no song has arrived since.
 */
class DownloadRun internal constructor(
    val wifiOnly: Boolean,
    val job: UUID? = null,
    internal var held: Boolean = false,
    asked: Int = 0
) {
    /** The songs that did not arrive in this run, after the ones that were [asked] before it. */
    internal val doubts = DownloadDoubts(asked)
}

/**
 * A job that takes the place of the one before it, although nothing changed for the queue. It
 * begins after [delayMillis] at the earliest, and one that [needsRoom] when Android has room on its
 * storage. WorkManager lets a job wait longer after each of its starts, and a new job begins
 * without that count.
 */
class NextJob(
    val delayMillis: Long = 0,
    val needsRoom: Boolean = false,
    /** The runs in a row in which the queue stood still before this job. */
    val stoodStill: Int = 0
) {
    companion object {
        /** A job that begins ten seconds after the one before it, which has run for [millis]. */
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun after(millis: Long, needsRoom: Boolean = false) = NextJob(
            (DownloadRetry.WAIT_SECONDS * 1_000 - millis).coerceAtLeast(0),
            needsRoom
        )

        /**
         * The job after a run in which the queue stood still, as it did in [count] runs before it.
         * Each such job waits twice as long as the one before, up to five hours.
         */
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun standingStill(count: Int, needsRoom: Boolean) = NextJob(
            (DownloadRetry.WAIT_SECONDS * 1_000 shl count.coerceAtMost(DOUBLINGS))
                .coerceAtMost(LONGEST_MILLIS),
            needsRoom,
            count + 1
        )

        private const val DOUBLINGS = 11
        private const val LONGEST_MILLIS = 5 * 3_600_000L
    }
}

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

        /**
         * Queues a job that works through the queue, when a song waits, and gives its id. The job
         * takes the place of the one before it, which Android stops a moment later.
         */
        fun startJob(next: NextJob): UUID?
    }

    private var run: DownloadRun? = null
    private var turn: DownloadTurn? = null

    /** Whether another job follows the run of now, also when that run holds the queue. */
    private var again = false

    /** The job that was queued last. */
    private var latest: UUID? = null

    /** The jobs that another one took the place of. */
    private val replaced = mutableSetOf<UUID>()
    private val nudge = Channel<Unit>(Channel.CONFLATED)

    /** The song that has its turn. */
    @Synchronized
    fun current(): String? = turn?.track?.id

    /**
     * Makes sure that a job works through the queue. A job that waits for its network is replaced,
     * so that it follows the rule of now. A run of now goes on. When something that it can have
     * waited for has [changed], another job follows it, because it may just hold the queue.
     */
    @Synchronized
    fun wake(changed: Boolean = false) {
        if (run != null) {
            again = again || changed
            return
        }
        startJob(NextJob())
    }

    private fun startJob(next: NextJob) {
        val job = queue.startJob(next) ?: return
        latest?.let(replaced::add)
        latest = job
    }

    /** Ends a wait between two tries, see [pause]. */
    fun nudge() {
        nudge.trySend(Unit)
    }

    /**
     * Begins [run], unless another job took the place of its job. Android can start a job in the
     * moment in which it is replaced and stops it right after that, and the song of such a run
     * would stop as well. A run that did not begin gets no turn. It says whether the run began.
     *
     * A job is refused once. Android starts it a second time only when it did not take the job that
     * was to replace it, as with a full storage, and no other job comes to the songs then.
     */
    @Synchronized
    fun begin(run: DownloadRun): Boolean {
        if (replaced.remove(run.job)) return false
        // Android has stopped the jobs before the last one when that one begins.
        if (run.job == latest) replaced.clear()
        again = false
        this.run = run
        return true
    }

    /** Whether [of] is the run that works through the queue. */
    @Synchronized
    fun works(of: DownloadRun): Boolean = run === of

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
        run?.doubts?.forget(trackId)
        if (running != null) nudge()
        return running == null
    }

    /** Cancels every song that waits or has its turn, and gives the song that had its turn. */
    @Synchronized
    fun stopAll(): String? {
        try {
            queue.removeWaiting()
            run?.doubts?.forgetAll()
        } finally {
            turn?.also {
                // A song whose file is complete is saved at this moment, and keeps its place.
                val _ = it.cancel()
                nudge()
            }
        }
        return turn?.track?.id
    }

    /**
     * Sets the song that has its turn aside with [add] and gives what follows, or null when the
     * song was cancelled. A cancel comes before this step or finds the song set aside, so the song
     * can come back as a new one either way.
     */
    @Synchronized
    fun setAside(add: () -> DownloadDoubts.Next): DownloadDoubts.Next? =
        if (turn?.cancelled == false) add() else null

    /** The turn of the next song, or null when [of] is over or did not begin. */
    @Synchronized
    fun next(of: DownloadRun): DownloadTurn? {
        if (run !== of) return null
        finishTurn()
        // What was cancelled or switched before this turn is seen here, so it does not end a wait
        // of this turn.
        nudge.tryReceive()
        turn = queue.next(of)
        if (turn == null) {
            queue.idle()
            run = null
            wake()
        }
        return turn
    }

    /**
     * The end of [of], also when Android stopped it. Android then starts the job again by itself,
     * under the rule that it was queued with, so a job of its own is queued only when [wifiOnly]
     * gives another rule or something changed for a queue that is held, see [wake], or when the run
     * asks for a [next] one. The rule is read under the lock, so that no switch is missed.
     */
    @Synchronized
    fun end(of: DownloadRun, next: NextJob? = null, wifiOnly: () -> Boolean) {
        finishTurn()
        queue.idle()
        if (run === of) {
            run = null
            if (again || of.wifiOnly != wifiOnly()) wake() else next?.let(::startJob)
        }
    }

    /** A song that was cancelled while it ran leaves nothing behind. */
    private fun finishTurn() {
        turn?.takeIf { it.cancelled }?.let { queue.drop(it.track.id) }
        turn = null
    }

    /** Waits for [millis], or until the turn was cancelled or a switch changed. */
    suspend fun pause(millis: Long) {
        val _ = withTimeoutOrNull(millis) { nudge.receive() }
    }
}
