package io.github.yyan115.opentune.data

import java.util.concurrent.atomic.AtomicLong

/**
 * Watches the main thread while a screen of the app shows. The main thread draws the screen and takes the taps, so a main thread that does not
 * answer within [limitMs] is a frozen screen. A freeze is written once, with the place where the main thread stands, and its end with its length.
 *
 * [post] runs a task on the main thread, [mainStack] reads the stack of the main thread, [fault] writes the freeze and [line] its end. [clock]
 * counts milliseconds while the device is awake, so the sleep of the device is no freeze.
 */
class FreezeWatch(
    private val post: (Runnable) -> Unit,
    private val mainStack: () -> Array<StackTraceElement>,
    private val fault: (String) -> Unit,
    private val line: (String) -> Unit,
    private val limitMs: Long = LIMIT_MS,
    private val clock: () -> Long = android.os.SystemClock::uptimeMillis,
) {
    private var thread: Thread? = null

    @Synchronized fun start() {
        if (thread != null) return
        thread = Thread(::watch, "freeze-watch").apply { isDaemon = true; start() }
    }

    @Synchronized fun stop() {
        thread?.interrupt()
        thread = null
    }

    private fun watch() {
        val answered = AtomicLong(Long.MIN_VALUE)
        try {
            while (!Thread.currentThread().isInterrupted) {
                val sent = clock()
                post(Runnable { answered.set(clock()) })
                Thread.sleep(limitMs)
                if (answered.get() >= sent) continue
                fault("main thread blocked for over $limitMs ms at ${place(mainStack())}")
                while (answered.get() < sent) Thread.sleep(POLL_MS)
                line("screen responding again after ${answered.get() - sent} ms")
            }
        } catch (stopped: InterruptedException) {
            //noinspection SilentCatch: stop() ends the watch when the last screen of the app closes, which is no failure
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        /** A screen that takes no tap for this long is frozen to the listener. Android itself reports an app that does not respond after 5 s. */
        const val LIMIT_MS = 2_000L
        private const val POLL_MS = 100L
        private const val FRAMES = 8

        /** The top frames of the stack, as class, method and line. Classes and methods name code and nothing of the listener. */
        fun place(stack: Array<StackTraceElement>): String =
            stack.take(FRAMES).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }.ifEmpty { "no stack" }
    }
}
