package io.github.yyan115.opentune

import android.content.res.Resources
import android.os.Build
import android.os.SystemClock

/**
 * The windows of the bars at the bottom of the screen: the navigation bar of the system or, on a
 * large screen, the taskbar of the launcher.
 *
 * When the size or the density of the display changes, Android 12L to 14 take the bar away and make
 * a new one, now and then more than once. On an emulator that takes up to six seconds. The app is
 * told the height of the old bar, then none, then the height of the new one, and a list that stands
 * at its end moves each time. A test that changes the screen waits here until the bars are done.
 */
internal object SystemBarWindows {
    private const val LIMIT_MS = 30_000L
    private const val LARGE_SCREEN_DP = 600

    /**
     * The services whose processes make the bars. Android runs the dump of a service on the main
     * thread of its process, behind the work that already waits there, so an answer means that the
     * process has handled every change of the screen that was made before. A device without one of
     * them answers that there is no such service.
     */
    private val makers = listOf(
        "com.android.systemui/.SystemUIService NavigationBarController",
        "com.google.android.apps.nexuslauncher/com.android.quickstep.TouchInteractionService"
    )
    private val title = Regex("""Window\{(\S+) \S+ (\S*(?:NavigationBar|Taskbar)\S*)\}""")
    private val frame =
        Regex("""\b[mM]?[fF]rame=\[-?\d+,(-?\d+)\]\[(-?\d+),(-?\d+)\]""")

    private data class Bar(
        val id: String,
        val taskbar: Boolean,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val drawn: Boolean
    )

    private fun read(): List<Bar> =
        ScreenOverride.shell("dumpsys window windows").split("Window #").drop(1).mapNotNull {
            val (id, name) = title.find(it.lineSequence().first())?.destructured
                ?: return@mapNotNull null
            val (top, right, bottom) =
                frame.find(it)?.destructured?.toList()?.map(String::toInt) ?: listOf(0, 0, 0)
            Bar(id, "Taskbar" in name, top, right, bottom, "mHasSurface=true" in it)
        }

    /** Whether [bars] have the form that they keep on the screen that is set now. */
    private fun final(bars: List<Bar>, screen: ScreenOverride.Screen): Boolean {
        val bar = bars.singleOrNull() ?: return false
        val inside = bar.right <= screen.width && bar.bottom <= screen.height
        val atTheEdge = inside && (bar.right == screen.width || bar.bottom == screen.height)
        // On Android 16 a phone has the taskbar as well.
        val kindFollowsTheSize =
            Build.VERSION.SDK_INT in Build.VERSION_CODES.S_V2..Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        return bar.drawn && atTheEdge &&
            (!kindFollowsTheSize || bar.taskbar == screen.smallestWidthDp >= LARGE_SCREEN_DP)
    }

    /**
     * Whether the keys Back and Home are drawn on the screen. An emulator says so in a property,
     * and a device in the settings of its system.
     */
    private val keysOnTheScreen by lazy {
        when (ScreenOverride.shell("getprop qemu.hw.mainkeys").trim()) {
            "1" -> false

            "0" -> true

            else -> Resources.getSystem().run {
                getBoolean(getIdentifier("config_showNavigationBar", "bool", "android"))
            }
        }
    }

    /**
     * Makes the [change] of the screen and returns when the bars are done with it. A device with
     * keys of its own can have no bar.
     */
    fun settleAfter(change: () -> Unit) {
        change()
        val screen = ScreenOverride.now()
        val end = SystemClock.uptimeMillis() + LIMIT_MS
        var bars = read()
        var done = false
        while (!done) {
            check(SystemClock.uptimeMillis() < end) {
                "The bars of the system are not done with $screen after $LIMIT_MS ms: $bars"
            }
            val before = bars
            val inFinalForm =
                if (before.isEmpty()) !keysOnTheScreen else final(before, screen)
            if (inFinalForm) {
                makers.forEach { ScreenOverride.shell("dumpsys activity service $it") }
            } else {
                Thread.sleep(50)
            }
            bars = read()
            done = inFinalForm && bars == before
        }
    }
}
