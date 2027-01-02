package io.github.yyan115.opentune.data

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Watches the main thread while a screen of the app shows. The main thread draws the screen and
 * takes the taps, so a main thread that does not answer within [limitMs] is a frozen screen. A
 * freeze is written once, with the place where the main thread stands, and its end with its length.
 *
 * [post] runs a task on the main thread, [mainStack] reads the stack of the main thread, [fault]
 * writes the freeze and [line] its end. [clock] counts milliseconds while the device is awake, so
 * the sleep of the device is no freeze. [pause] waits between two looks.
 */
class FreezeWatch(
    private val post: (Runnable) -> Unit,
    private val mainStack: () -> Array<StackTraceElement>,
    private val fault: (String) -> Unit,
    private val line: (String) -> Unit,
    private val limitMs: Long = LIMIT_MS,
    private val clock: () -> Long = android.os.SystemClock::uptimeMillis,
    private val pause: (Long) -> Unit = Thread::sleep
) {
    private var thread: Thread? = null
    private val pollMs = (limitMs / 8).coerceIn(10, 250)

    @Synchronized fun start() {
        if (thread != null) return
        thread = Thread(::watch, "freeze-watch").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized fun stop() {
        thread?.interrupt()
        thread = null
    }

    /**
     * Asks the main thread for an answer every [pollMs] and keeps the time of its last answer. A
     * freeze lasts from the last answer before it to the first answer after it, so its length is
     * known to within [pollMs]. The freeze is written once the question stood unanswered for
     * [limitMs] of the looks of this thread. A stop of the whole phone holds this thread too, so
     * the time between two looks counts for two pauses at most.
     */
    private fun watch() {
        val answered = AtomicLong(clock())
        val asking = AtomicBoolean(false)
        var frozenSince: Long? = null
        var looked = clock()
        var unanswered = 0L
        try {
            while (!Thread.currentThread().isInterrupted) {
                val now = clock()
                val passed = (now - looked).coerceAtMost(2 * pollMs)
                unanswered = if (asking.get()) unanswered + passed else 0
                looked = now
                if (asking.compareAndSet(false, true)) {
                    post(
                        Runnable {
                            answered.set(clock())
                            asking.set(false)
                        }
                    )
                }
                val last = answered.get()
                val since = frozenSince
                if (since == null && unanswered >= limitMs) {
                    frozenSince = last
                    fault("main thread blocked for over $limitMs ms at ${place(mainStack())}")
                } else if (since != null && last > since) {
                    frozenSince = null
                    line("screen responding again after ${last - since} ms")
                }
                pause(pollMs)
            }
        } catch (stopped: InterruptedException) {
            //noinspection SilentCatch: stop() ends the watch when the last screen of the app closes, which is no failure
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        /**
         * A screen that takes no tap for this long is frozen to the listener. Android itself
         * reports an app that does not respond after 5 s.
         */
        const val LIMIT_MS = 2_000L

        /**
         * A call that hands a long queue to Android stands more than twenty frames below the player
         * that started it, so the part of the stack that is written reaches down to the main loop.
         */
        private const val FRAMES = 40

        /**
         * The top frames of the stack, as class, method and line. Classes and methods name code and
         * nothing of the listener.
         */
        fun place(stack: Array<StackTraceElement>): String =
            stack.take(FRAMES).joinToString(" < ") {
                "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
            }.ifEmpty { "no stack" }
    }
}
