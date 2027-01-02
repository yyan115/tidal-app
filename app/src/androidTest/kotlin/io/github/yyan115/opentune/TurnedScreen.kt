package io.github.yyan115.opentune

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import io.github.yyan115.opentune.companion.BackdropActivity

/**
 * A device that lies on its side for the whole run, turned by [quarters]. The runner argument
 * turned says so, see scripts/run_device_tests.sh. A screen that stands upright by mistake would
 * pass the tests and say nothing about one on its side.
 */
internal class TurnedScreen(
    private val context: Context,
    private val testApp: String,
    private val quarters: Int
) {
    private val display = context.getSystemService(DisplayManager::class.java)
        .getDisplay(Display.DEFAULT_DISPLAY)

    /** Why the test that runs does not lie on its side, or null. */
    var problem: String? = null
        private set

    private fun setting(name: String) = Settings.System.getInt(context.contentResolver, name, -1)

    private fun lies() = display.rotation == quarters &&
        setting(Settings.System.USER_ROTATION) == quarters &&
        setting(Settings.System.ACCELEROMETER_ROTATION) == 0

    /**
     * Lays the device on its side before a test. The launcher of a phone stays upright, and the bar
     * of Android locks the screen the way it finds it there, a moment later. So a test that goes to
     * the launcher leaves the device upright, and the turn has to stay for some looks.
     */
    fun turn() {
        problem = null
        if (lies()) return
        BackdropActivity.show(context, testApp)
        val end = SystemClock.elapsedRealtime() + LIMIT_MS
        var looks = 0
        while (looks < LOOKS) {
            if (lies()) {
                looks++
            } else {
                looks = 0
                if (SystemClock.elapsedRealtime() > end) {
                    problem = "The screen is turned by ${display.rotation} and not by $quarters " +
                        "quarters"
                    return
                }
                val _ = ScreenOverride.shell("settings put system accelerometer_rotation 0")
                val _ = ScreenOverride.shell("settings put system user_rotation $quarters")
            }
            Thread.sleep(100)
        }
    }

    private companion object {
        const val LIMIT_MS = 30_000L
        const val LOOKS = 5
    }
}
