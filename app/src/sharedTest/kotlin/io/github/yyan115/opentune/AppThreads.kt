package io.github.yyan115.opentune

import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/** The threads on which the app works in the background. The tests of one process share them. */
object AppThreads {
    private const val LIMIT_MS = 5_000L
    private const val NAME = "DefaultDispatcher-worker"
    private const val WORKER = "kotlinx.coroutines.scheduling.CoroutineScheduler\$Worker"

    /** A thread can hand its work to another one between the looks at both, so one is too few. */
    private const val LOOKS = 2

    /**
     * Waits until the threads of Dispatchers.IO and of Dispatchers.Default have nothing to do, and
     * returns whether that came. A coroutine that was cancelled goes on until it asks, so its end
     * says nothing about the thread that it runs on. Work that waits for a timer, as in a delay,
     * takes no thread and counts as none.
     *
     * The wait looks at the threads and takes none of them. A wait that took all of them at the end
     * of each test made the pool lose the call that wakes a thread: the next task stayed in the
     * queue while every thread slept, and a run of the device tests stood still.
     */
    @androidx.annotation.CheckResult
    fun awaitFree(limitMs: Long = LIMIT_MS): Boolean {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMs)
        // Work that was handed over before has begun once a task that came after it runs.
        for (dispatcher in listOf(Dispatchers.IO, Dispatchers.Default)) {
            val begun = CountDownLatch(1)
            dispatcher.asExecutor().execute(begun::countDown)
            if (!begun.await(end - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                Log.w("AppThreads", "A task of $dispatcher has not begun, busy: ${busy()}")
                return false
            }
        }
        var free = 0
        while (true) {
            val busy = busy()
            free = if (busy.isEmpty()) free + 1 else 0
            if (free == LOOKS) return true
            // A look that found nothing at work is no reason to give up after a stop of the phone.
            if (busy.isNotEmpty() && System.nanoTime() > end) {
                Log.w("AppThreads", "Threads of the app are still at work: $busy")
                return false
            }
            Thread.sleep(1)
        }
    }

    /** The threads that do not sleep, each with the place in the code where it is. */
    private fun busy(): Map<String, StackTraceElement?> = Thread.getAllStackTraces()
        .filterKeys { it.name.startsWith(NAME) }
        .mapValues { (_, stack) ->
            stack.firstOrNull {
                !it.className.endsWith("Unsafe") && it.className != LockSupport::class.java.name
            }
        }
        .filterValues { it?.className != WORKER || it.methodName != "park" }
        .mapKeys { it.key.name }
}
