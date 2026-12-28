package io.github.yyan115.opentune

import android.os.Looper
import java.io.File
import java.time.Duration
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

internal const val LIMIT_SECONDS = 20

/**
 * Lets time pass until the main thread has a task or [done] holds. It runs no task itself, so that
 * a test that counts the steps of some work runs each one of them.
 */
internal fun awaitTask(what: String, done: () -> Boolean = { false }) {
    val main = shadowOf(Looper.getMainLooper())
    val end = System.nanoTime() + LIMIT_SECONDS * 1_000_000_000L
    while (main.isIdle && !done()) {
        if (System.nanoTime() >= end) outOfTime(LIMIT_SECONDS, what)
        ShadowSystemClock.advanceBy(Duration.ofMillis(5))
        Thread.sleep(1)
    }
}

/**
 * Fails a wait that has reached its limit. The message holds what tells a fault of the app from a
 * computer that stood still: the processor time of this process, the load of the computer and the
 * stacks of all threads.
 */
internal fun outOfTime(seconds: Int, what: String): Nothing {
    val stacks = Thread.getAllStackTraces().entries.sortedBy { it.key.name }
        .joinToString("\n") { (thread, stack) ->
            thread.name + " " + thread.state + stack.joinToString("") { "\n    at $it" }
        }
    val load = File("/proc/loadavg").takeIf(File::exists)?.readText()?.trim()
    throw AssertionError(
        "After $seconds s: $what\n${processorTime()}\nLoad of the computer: $load\n$stacks"
    )
}

/** The time that the processor has worked for this process, as Linux counts it. */
private fun processorTime(): String {
    val stat =
        File("/proc/self/stat").takeIf(File::exists)?.readText() ?: return "Processor time: ?"
    // The fields after the name of the process, which is in brackets. The 12th and 13th of them
    // are the time in user code and in the kernel, in hundredths of a second.
    val fields = stat.substringAfterLast(") ").split(' ')
    val seconds = (fields[11].toLong() + fields[12].toLong()) / 100
    return "Processor time of this process: $seconds s"
}
