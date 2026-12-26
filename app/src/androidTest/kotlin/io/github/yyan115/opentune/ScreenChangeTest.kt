package io.github.yyan115.opentune

import android.os.SystemClock
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A test that changes the screen starts when Android is done with the change. The bars of the
 * system came and went for seconds after a change from a tablet to a phone, and a list at its end
 * stood at another place when a test looked again.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ScreenChangeTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()

    /** The heights of the bar at the bottom that the app is told in its first two seconds. */
    private fun heightsOfTheBar(): List<Int> {
        val heights = mutableListOf<Int>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val end = SystemClock.uptimeMillis() + 2_000
            while (SystemClock.uptimeMillis() < end) {
                scenario.onActivity { activity ->
                    activity.window.decorView.rootWindowInsets?.let {
                        val height = WindowInsetsCompat.toWindowInsetsCompat(it)
                            .getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                        if (heights.lastOrNull() != height) heights += height
                    }
                }
                Thread.sleep(10)
            }
        }
        return heights
    }

    /**
     * The heights after a change to the screen of [size] and [density]. The launcher of Android 13
     * can crash seconds after a change, while it moves its icons to another grid. Its taskbar goes
     * with it, which says nothing about the wait for the change, so the app is started again.
     */
    private fun heightsAfterTheChangeTo(size: String, density: String): List<Int> {
        repeat(5) {
            ScreenOverride.set(size, density)
            val makers = SystemBarWindows.processes()
            val heights = heightsOfTheBar()
            if (SystemBarWindows.processes() == makers) return heights
        }
        throw AssertionError("A process that makes the bars ended five times on $size")
    }

    @Test fun theBarAtTheBottomKeepsItsHeightAfterAChangeOfTheScreen() {
        val before = ScreenOverride.read()
        try {
            // 640 dp are a large screen, which has a taskbar on Android 12L and later, and 320 dp
            // are a phone.
            for ((size, density) in listOf("640x1280" to "160", "480x854" to "240")) {
                val heights = heightsAfterTheChangeTo(size, density)
                assertEquals("Heights of the bar on $size: $heights", 1, heights.size)
            }
        } finally {
            before.restore()
        }
    }
}
