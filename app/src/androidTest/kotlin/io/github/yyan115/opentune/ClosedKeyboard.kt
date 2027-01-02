package io.github.yyan115.opentune

import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/**
 * Closes the keyboard after a test that types, while the screen of the test is still open. So it
 * runs inside the rule of the screen. The keyboard takes the Back key while it shows. When the
 * screen ends before the keyboard closes, Android 16 leaves that in place for the windows that open
 * next in the same process, and the first Back key of the next test closes a keyboard that is not
 * there.
 */
class ClosedKeyboard : ExternalResource() {
    override fun after() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val keyboard = instrumentation.targetContext.getSystemService(
            InputMethodManager::class.java
        )
        fun shown(window: View) =
            ViewCompat.getRootWindowInsets(window)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        var windows = 0
        instrumentation.runOnMainSync { windows = WindowInspector.getGlobalWindowViews().size }
        // This rule stands inside the one of the screen, so that it closes the keyboard over it.
        check(windows > 0) { "The screen ended before the keyboard was closed" }
        // A field that keeps the focus can ask for the keyboard once more.
        instrumentation.runOnMainSync {
            WindowInspector.getGlobalWindowViews().forEach { it.findFocus()?.clearFocus() }
        }
        val end = System.currentTimeMillis() + 5_000
        var closedSince = 0L
        while (true) {
            var open = false
            instrumentation.runOnMainSync {
                WindowInspector.getGlobalWindowViews().forEach { window ->
                    open = open || shown(window)
                    keyboard.hideSoftInputFromWindow(window.windowToken, 0)
                }
            }
            val now = System.currentTimeMillis()
            // A keyboard that was asked for a moment ago is not shown yet, so it counts as closed
            // once it stays away. The time is compared only after a look that found it open, so a
            // stop of the phone does not end the wait for a keyboard that is closed.
            if (open) {
                closedSince = 0
                check(now < end) { "The keyboard stayed open" }
            } else if (closedSince == 0L) {
                closedSince = now
            } else if (now - closedSince >= SETTLE_MS) {
                return
            }
            Thread.sleep(50)
        }
    }

    private companion object {
        const val SETTLE_MS = 300L
    }
}
