package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** The bars of the system that the window of a test reports, drawn over the app. */
internal object SystemBars {
    /**
     * The height in pixels of the bar at the bottom of the screen, or 0 when the window reports
     * none. It is the three buttons of the navigation, the handle of a gesture or the taskbar of a
     * large screen, whatever the device has.
     */
    fun bottom(compose: ComposeTestRule): Int = runCatching {
        val window = (compose as AndroidComposeTestRule<*, *>).activity.window
        ViewCompat.getRootWindowInsets(window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
    }.getOrDefault(0)
}
