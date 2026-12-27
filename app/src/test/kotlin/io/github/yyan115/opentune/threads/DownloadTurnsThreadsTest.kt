package io.github.yyan115.opentune.threads

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadRun
import io.github.yyan115.opentune.data.DownloadTurn
import io.github.yyan115.opentune.data.DownloadTurns
import io.github.yyan115.opentune.data.NextJob
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.junit.Test

/**
 * The songs of the download queue get their turns from the worker while the screens add and cancel
 * songs. A song that was cancelled before its turn gets none, a song that was cancelled in its turn
 * is not saved, and a song that waits always has a run or a job that comes to it. A job begins no
 * run when another one has replaced it. A run that nobody is signed in for leaves the songs without
 * a job, unless the listener signed in after the run had asked.
 */
class DownloadTurnsThreadsTest {
    /** The queue without Android. Every call is one step, as it is for the stored queue. */
    private class Songs : DownloadTurns.Queue {
        private val waiting = LinkedHashSet<String>()
        private var job = false
        private var last = 0L
        private var taken = 0L
        private var stopped = 0L

        @Synchronized fun add(id: String) = waiting.add(id)

        /** Android starts the worker for the last job. */
        @Synchronized fun takeJob(): UUID {
            job = false
            taken = last
            return UUID(0, last)
        }

        /** Android puts the job back when it stopped it. */
        @Synchronized fun putJobBack() {
            job = true
        }

        /**
         * The job that the last one took the place of. Android stops it before the last begins, so
         * it begins once at most.
         */
        @Synchronized fun replacedJob(): UUID? {
            val job = last - 1
            if (job < 1 || taken > job || stopped == job) return null
            stopped = job
            return UUID(0, job)
        }

        @Synchronized fun waitForNobody() = waiting.isNotEmpty() && !job

        @Synchronized override fun next(run: DownloadRun) =
            waiting.firstOrNull()?.let { DownloadTurn(Track(it, "Song", "Artist")) {} }

        @Synchronized override fun remove(trackId: String) {
            waiting.remove(trackId)
        }

        @Synchronized override fun removeWaiting() = waiting.clear()

        override fun drop(trackId: String) = Unit

        override fun idle() = Unit

        @Synchronized override fun startJob(next: NextJob): UUID? {
            if (waiting.isEmpty()) return null
            job = true
            return UUID(0, ++last)
        }
    }

    @Param(name = "song", gen = IntGen::class, conf = "1:2")
    class Checked {
        private val songs = Songs()
        private val turns = DownloadTurns(songs)

        // The worker uses these on one thread at a time.
        private var run: DownloadRun? = null
        private var turn: DownloadTurn? = null

        private val signIns = AtomicInteger()
        private var asked = 0

        /** The number of sign-ins at the last request that no one was signed in for. */
        private var held = -1

        @Operation fun add(@Param(name = "song") song: Int) {
            if (songs.add("$song")) turns.wake()
        }

        @Operation fun signIn() {
            signIns.incrementAndGet()
            turns.wake(changed = true)
        }

        @Operation fun cancel(@Param(name = "song") song: Int) = turns.cancel("$song")

        @Operation fun stopAll() = turns.stopAll()

        @Operation(nonParallelGroup = "worker")
        fun next(): String? {
            // Android starts the next job when the one that it started was replaced before that.
            while (run == null) {
                run = DownloadRun(false, songs.takeJob()).takeIf(turns::begin)
            }
            turn = turns.next(run!!)
            asked = signIns.get()
            if (turn == null) run = null
            return turn?.track?.id
        }

        /** TIDAL refuses the session, so the run ends and the songs wait for a sign-in. */
        @Operation(nonParallelGroup = "worker")
        fun hold() {
            if (turn == null) return
            run?.let { of ->
                turns.end(of) { of.wifiOnly }
                held = asked
            }
            run = null
            turn = null
        }

        @Operation(nonParallelGroup = "worker")
        fun commit() = turn?.commit()

        /** The network is gone, so a job without the count of this one takes its place. */
        @Operation(nonParallelGroup = "worker")
        fun lost() {
            run?.let { of -> turns.end(of, NextJob()) { of.wifiOnly } }
            run = null
            turn = null
        }

        /** Android stops the job and starts it again later. */
        @Operation(nonParallelGroup = "worker")
        fun stopped() {
            run?.let { of ->
                turns.end(of) { of.wifiOnly }
                songs.putJobBack()
            }
            run = null
            turn = null
        }

        /** Android starts a job in the moment in which another one takes its place. */
        @Operation(nonParallelGroup = "worker")
        fun replacedJobBegins(): Boolean {
            val job = (if (run == null) songs.replacedJob() else null) ?: return false
            return turns.begin(DownloadRun(false, job))
        }

        @Validate fun everySongThatWaitsHasARunOrAJob() =
            check(run != null || held == signIns.get() || !songs.waitForNobody()) {
                "A song waits, and nothing comes to it"
            }
    }

    /** What the turns must be: one step at a time. */
    class Sequential {
        private val waiting = LinkedHashSet<Int>()
        private var turn: Int? = null
        private var cancelled = false
        private var committed = false
        fun add(song: Int) {
            waiting += song
        }
        fun cancel(song: Int): Boolean {
            if (turn != song || !committed) waiting -= song
            if (turn == song && !committed) cancelled = true
            return turn != song
        }
        fun stopAll(): String? {
            waiting.clear()
            if (!committed) cancelled = true
            return turn?.toString()
        }
        fun next(): String? {
            turn = waiting.firstOrNull()
            cancelled = false
            committed = false
            return turn?.toString()
        }
        fun commit(): Boolean? {
            if (turn == null) return null
            if (!cancelled) committed = true
            return !cancelled
        }
        fun stopped() {
            turn = null
        }
        fun lost() {
            turn = null
        }
        fun hold() {
            turn = null
        }
        fun signIn() = Unit
        fun replacedJobBegins() = false
    }

    @Test fun modelChecking() = ModelChecks.check(Checked::class, Sequential::class)
}
