package io.github.yyan115.opentune

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.platform.app.InstrumentationRegistry

private const val NO_FOCUS = "No window has the focus"

/**
 * How Back is sent: as the gesture of the system, as the key of a button, or as that key from the
 * shell, for a test that leaves the input of its own process alone.
 */
enum class Back { Gesture, Key, Shell }

/**
 * Back for the window that is meant. Android gives a key to the window that has the focus when it
 * handles the key, and a sheet, a dialog or the full player gets the focus some moments after
 * Compose has its content. A key that comes sooner closes the window below or is dropped, and
 * nobody sends it again.
 */
object KeyToTheWindow {
    private const val LIMIT_MS = 10_000L

    /** Sends [back] once the window that holds [tag] has the focus. */
    fun backFrom(
        compose: ComposeTestRule,
        tag: String,
        back: Back = Back.Gesture,
        limitMillis: Long = LIMIT_MS
    ) {
        val _ = runCatching {
            compose.waitUntil(limitMillis) {
                compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any {
                    (it.root as ViewRootForTest).view.hasWindowFocus()
                }
            }
        }.onFailure { throw AssertionError(NO_FOCUS, it) }
        send(back)
    }

    /**
     * Sends [back] once the window that was shown last, of those that take keys, has the focus.
     * Gives that window, which a test can wait for to be gone.
     */
    fun backFromTheTopWindow(back: Back = Back.Gesture, limitMillis: Long = LIMIT_MS): View {
        val end = SystemClock.uptimeMillis() + limitMillis
        var window = topWindow()
        while (window?.hasWindowFocus() != true) {
            if (SystemClock.uptimeMillis() >= end) throw AssertionError(NO_FOCUS)
            SystemClock.sleep(20)
            window = topWindow()
        }
        send(back)
        return window
    }

    private fun send(back: Back) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        when (back) {
            Back.Gesture -> {
                val _ = instrumentation.uiAutomation.performGlobalAction(GLOBAL_ACTION_BACK)
            }

            Back.Key -> instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

            Back.Shell -> {
                val _ = ScreenOverride.shell("input keyevent KEYCODE_BACK")
            }
        }
    }

    private fun topWindow(): View? = WindowInspector.getGlobalWindowViews().lastOrNull {
        val flags = (it.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
        it.isShown && flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
    }
}
