package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The tests run with the clock of a phone, which an app reads without a call into the kernel. The
 * kernel of the Android 10 emulator asks the emulator for the time on an AMD processor and on a
 * slow Intel machine, and a read takes 10 to 20 microseconds. Android reads the clock for every
 * text that an app hands to it, so the hand-over of a long play queue took ten times as long. The
 * options that prevent it are in scripts/boot_emulator.sh.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorClockTest {
    @Test fun theClockIsReadInLessThanAMicrosecond() {
        // The shortest round counts, because a busy machine makes a round longer and never shorter.
        val nanoseconds = (1..ROUNDS).minOf {
            val from = System.nanoTime()
            repeat(READS) { System.nanoTime() }
            (System.nanoTime() - from) / READS
        }
        assertTrue(
            "A read of the clock takes $nanoseconds ns, and it may take $MAX_READ_NS ns. " +
                "The emulator has a slow clock. See scripts/boot_emulator.sh.",
            nanoseconds <= MAX_READ_NS
        )
    }

    /** The processors of the emulator agree on the time, so that no thread sees it go back. */
    @Test fun theClockNeverGoesBackBetweenThreads() {
        val latest = AtomicLong(System.nanoTime())
        val longestStepBack = AtomicLong(0)
        val end = System.nanoTime() + WATCH_NS
        List(Runtime.getRuntime().availableProcessors() * 2) {
            thread {
                do {
                    val seen = latest.get()
                    val now = System.nanoTime()
                    if (now < seen) longestStepBack.accumulateAndGet(seen - now, ::maxOf)
                    latest.accumulateAndGet(now, ::maxOf)
                } while (now < end)
            }
        }.forEach { it.join() }
        assertEquals("The clock went back by this many ns", 0L, longestStepBack.get())
    }

    private companion object {
        const val ROUNDS = 20
        const val READS = 1_000
        const val MAX_READ_NS = 1_000L
        const val WATCH_NS = 1_000_000_000L
    }
}
