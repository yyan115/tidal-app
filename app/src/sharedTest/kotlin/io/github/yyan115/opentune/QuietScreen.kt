package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeoutException

/**
 * Waits for a screen on which nothing happens. Android asks whether the limit is over before it
 * asks whether the screen was quiet, so a stop of the emulator inside the wait ends it although
 * nothing moved. A second wait returns at once then, and a screen that never rests fails both.
 */
object QuietScreen {
    /** Whether nothing happened for [quietMillis] within [limitMillis]. */
    fun settle(
        quietMillis: Long = 300,
        limitMillis: Long = 5_000,
        wait: (Long, Long) -> Unit = { quiet, limit ->
            InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(quiet, limit)
        }
    ): Boolean {
        fun rests() = try {
            wait(quietMillis, limitMillis)
            true
        } catch (_: TimeoutException) {
            false
        }
        return rests() || rests()
    }
}
