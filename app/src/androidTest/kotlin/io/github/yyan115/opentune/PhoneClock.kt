package io.github.yyan115.opentune

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * The time of a phone, and how much of it the phone stood still. An emulator on a busy machine
 * stops for seconds at a time, and the limit of a wait runs on meanwhile. The clock sleeps a short
 * step at a time, and what a step took far beyond its length is time in which nothing ran.
 */
open class PhoneClock(
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val time: () -> Long = SystemClock::uptimeMillis
) {
    private val stood = AtomicLong()
    private val steps = AtomicLong()

    /** The time of the phone in milliseconds. */
    open fun now() = time()

    /** The milliseconds for which the phone stood still since the clock began. */
    open fun stoodStill() = stood.get()

    /** How often the clock has looked at the time. */
    open fun counts() = steps.get()

    /** Sleeps one step and counts what it took beyond the step of a phone that runs. */
    fun step() {
        val before = time()
        sleep(STEP_MS)
        val took = time() - before
        if (took > SLOW_STEP_MS) {
            val _ = stood.addAndGet(took - SLOW_STEP_MS)
        }
        val _ = steps.incrementAndGet()
    }

    companion object {
        private const val STEP_MS = 50L
        private const val SLOW_STEP_MS = 250L

        /** The clock of this phone, whose thread starts with the first wait that needs it. */
        val phone: PhoneClock by lazy {
            PhoneClock().also { clock ->
                val _ = thread(isDaemon = true, name = "phone-clock") {
                    while (true) clock.step()
                }
            }
        }
    }
}
