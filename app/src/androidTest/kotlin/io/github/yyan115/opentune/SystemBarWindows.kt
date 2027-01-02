package io.github.yyan115.opentune

import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.ViewConfiguration
import androidx.test.platform.app.InstrumentationRegistry

/**
 * The windows of the bars at the bottom of the screen: the navigation bar of the system or, on a
 * large screen, the taskbar of the launcher.
 *
 * When the size or the density of the display changes, Android 12L to 14 take the bar away and make
 * a new one, now and then more than once. On an emulator that takes up to six seconds. The app is
 * told the height of the old bar, then none, then the height of the new one, and a list that stands
 * at its end moves each time. A test that changes the screen waits here until the bars are done.
 *
 * The launcher of the emulator does not always get there by itself. On Android 13 and 14 it keeps
 * the taskbar of a large screen on a phone when only the size changes and not the density, and it
 * can stand still after a change, for a minute and longer. Then no screen of the app closes in
 * time. Such a launcher is ended here. Android starts it again at once, and it makes everything
 * new for the screen that is set.
 */
internal object SystemBarWindows {
    private const val TAG = "SystemBarWindows"
    private const val LIMIT_MS = 30_000L
    private const val LARGE_SCREEN_DP = 600

    /**
     * How long nothing may change before the bars count as done. On Android 12L the launcher and
     * the system answered that they were done, and a new bar came half a second later.
     */
    private const val STEADY_MS = 1_000L

    /** How long bars of the wrong form may stand without a change before the launcher is ended. */
    private const val STUCK_MS = 3_000L

    private const val SYSTEM = "com.android.systemui"
    private const val LAUNCHER = "com.google.android.apps.nexuslauncher"

    /**
     * The services whose processes make the bars. Android runs the dump of a service on the main
     * thread of its process, behind the work that already waits there, so an answer means that the
     * process has handled every change of the screen that was made before. A device without one of
     * them answers that there is no such service.
     */
    private val makers = mapOf(
        SYSTEM to "$SYSTEM/.SystemUIService NavigationBarController",
        LAUNCHER to "$LAUNCHER/com.android.quickstep.TouchInteractionService"
    )

    /** What Android writes in the place of a dump that did not come. */
    private val noAnswer = listOf(
        "Failure while dumping the service",
        "RemoteException while dumping the service",
        "DUMP TIMEOUT"
    )
    private val window = Regex("""Window\{(\S+) \S+ (\S+)\}""")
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

    /**
     * What the makers show: the bars, every window of the two, and their processes. A maker that
     * changes its other windows is still at work, and one with a new process makes its bar again.
     */
    private data class Shown(
        val bars: List<Bar>,
        val windows: List<String>,
        val processes: List<String>
    )

    private fun read(): Shown {
        val bars = mutableListOf<Bar>()
        val windows = mutableListOf<String>()
        ScreenOverride.shell("dumpsys window windows").split("Window #").drop(1).forEach {
            val (id, name) = window.find(it.lineSequence().first())?.destructured ?: return@forEach
            if (makers.keys.any { maker -> "package=$maker" in it }) windows += "$name $id"
            if ("NavigationBar" !in name && "Taskbar" !in name) return@forEach
            val (top, right, bottom) =
                frame.find(it)?.destructured?.toList()?.map(String::toInt) ?: listOf(0, 0, 0)
            bars += Bar(id, "Taskbar" in name, top, right, bottom, "mHasSurface=true" in it)
        }
        return Shown(bars, windows.sorted(), processes())
    }

    /** The processes of the makers, by which a new start of one is seen. */
    fun processes(): List<String> =
        makers.keys.map { "$it ${ScreenOverride.shell("pidof $it").trim()}" }

    /**
     * The [screen] as it lies now. Android gives the size of a display that stands upright, and the
     * bars are where the display that is turned by a quarter has them.
     */
    private fun asShown(screen: ScreenOverride.Screen): ScreenOverride.Screen {
        val display = InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val turned = display.rotation % 2 != 0
        return if (turned) screen.copy(width = screen.height, height = screen.width) else screen
    }

    /** Whether [bars] have the form that they keep on the screen that is set now. */
    private fun final(bars: List<Bar>, screen: ScreenOverride.Screen): Boolean {
        if (bars.isEmpty()) return !keysOnTheScreen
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
     * Whether the keys Back and Home are drawn on the screen, as the phone itself says. A phone
     * with keys of its own has a permanent menu key. The newer images of the emulator keep their
     * property of the keys from the shell, and their setting says no also where a bar is drawn.
     */
    val keysOnTheScreen by lazy {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        !ViewConfiguration.get(context).hasPermanentMenuKey()
    }

    /** The makers that do not answer. Android waits some seconds for each. */
    private fun silent(): Set<String> = makers.filterValues { service ->
        val answer = ScreenOverride.shell("dumpsys activity service $service")
        noAnswer.any { it in answer }
    }.keys

    private fun endTheLauncher(reason: String) {
        Log.w(TAG, "The launcher is ended: $reason")
        ScreenOverride.shell("am force-stop $LAUNCHER")
    }

    /**
     * Waits until the processes that make the bars have handled every change of the screen that
     * was made before, also on a screen that is turned, where [settleAfter] cannot judge the bars.
     */
    fun awaitTheMakers() {
        val end = SystemClock.uptimeMillis() + LIMIT_MS
        var silent = silent()
        while (silent.isNotEmpty()) {
            check(SystemClock.uptimeMillis() < end) { "No answer of $silent after $LIMIT_MS ms" }
            if (LAUNCHER in silent) endTheLauncher("it gave no answer")
            Thread.sleep(50)
            silent = silent()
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
        var shown = read()
        var since = SystemClock.uptimeMillis()
        var heard = false
        while (true) {
            val stands = SystemClock.uptimeMillis() - since
            val final = final(shown.bars, asShown(screen))
            if (final && heard && stands >= STEADY_MS) return
            check(SystemClock.uptimeMillis() < end) {
                "The bars of the system are not done with $screen after $LIMIT_MS ms: ${shown.bars}"
            }
            if (!heard) {
                val silent = silent()
                heard = silent.isEmpty()
                if (LAUNCHER in silent) endTheLauncher("it gave no answer on $screen")
            } else if (!final && stands >= STUCK_MS) {
                endTheLauncher("the bars do not fit $screen: ${shown.bars}")
                since = SystemClock.uptimeMillis()
            }
            Thread.sleep(50)
            val now = read()
            if (now != shown) {
                shown = now
                since = SystemClock.uptimeMillis()
                heard = false
            }
        }
    }
}
