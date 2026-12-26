package io.github.yyan115.opentune.threads

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadTurn
import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.junit.Test

/**
 * The turn of a song in the download queue is cancelled by the screen and committed by the worker,
 * on two threads. A cancel is accepted until the song is committed, and a commit is accepted until
 * the song was cancelled, so that a song that left the queue is never saved and a song that is
 * saved is never cancelled. The transfer is told to stop by every accepted cancel.
 */
class DownloadTurnThreadsTest {
    class Checked {
        private val accepted = AtomicInteger()
        private val interruptions = AtomicInteger()
        private val turn = DownloadTurn(Track("t1", "Song", "Artist")) {}.also {
            it.interrupt = { interruptions.incrementAndGet() }
        }

        @Operation fun cancel() = turn.cancel().also { if (it) accepted.incrementAndGet() }

        @Operation fun commit() = turn.commit()

        @Operation fun cancelled() = turn.cancelled

        @Validate fun everyAcceptedCancelStopsTheTransfer() =
            check(accepted.get() == interruptions.get()) { "$accepted and $interruptions" }
    }

    /** What the turn must be: one step at a time. */
    class Sequential {
        private var cancelled = false
        private var committed = false
        fun cancel(): Boolean {
            if (!committed) cancelled = true
            return !committed
        }
        fun commit(): Boolean {
            if (!cancelled) committed = true
            return !cancelled
        }
        fun cancelled() = cancelled
    }

    @Test fun modelChecking() = ModelChecks.check(Checked::class, Sequential::class, before = 0)
}
