package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry

/**
 * A window that Android shows. The [owner] is the package that made it, which is "android" for a
 * notice of the system, the [type] is the name of its layer, such as "STATUS_BAR", and [height] is
 * the number of its pixel rows.
 */
data class ScreenWindow(val title: String, val owner: String, val type: String, val height: Int = 0)

/** The windows that Android shows, read from its own list, which begins with the topmost one. */
object ScreenWindows {
    /**
     * The layers that may lie over an app: the bars of the system and the keyboard, beside which
     * the texts of the app are judged, and a toast, which goes by itself. See [Readability].
     */
    private val allowed = setOf(
        "STATUS_BAR",
        "NAVIGATION_BAR",
        "NAVIGATION_BAR_PANEL",
        "INPUT_METHOD",
        "INPUT_METHOD_DIALOG",
        "TOAST"
    )

    /**
     * The layers of a window that has the package of the app and is no part of its screen: a toast,
     * and the picture that Android shows while the app starts. That picture fades out over the
     * first screen of the app, and a black page that was read under it was not black.
     */
    private val notItsScreen = setOf("TOAST", "APPLICATION_STARTING")

    private val title = Regex("""Window #\d+ Window\{\S+ (?:u\d+ )?(.*?)(?: EXITING)?\}:""")
    private val owner = Regex("""mOwnerUid=\d+ .*?package=(\S+)""")
    private val type = Regex("""mAttrs=\{.*? ty=(\w+)""")
    private val frame = Regex("""\b(?:mF|f)rame=\[-?\d+,(-?\d+)]\[-?\d+,(-?\d+)]""")

    /** What lies over the app under test now, without the windows that may lie there. */
    fun overTheApp(): List<ScreenWindow> = overTheApp(
        BottomStrip.shell("dumpsys window windows"),
        InstrumentationRegistry.getInstrumentation().targetContext.packageName
    )

    /** The windows of [list] that lie over the topmost window of [app] and may not. */
    internal fun overTheApp(list: String, app: String): List<ScreenWindow> {
        val shown = shown(list)
        if (shown.isEmpty()) throw AssertionError("Android listed no window: ${list.take(200)}")
        return shown.takeWhile { it.owner != app || it.type in notItsScreen }
            .filter { it.type !in allowed || isOpenedShade(it, shown) }
    }

    /** On Android 10 the shade with the notifications is the status bar, grown over the screen. */
    private fun isOpenedShade(window: ScreenWindow, shown: List<ScreenWindow>) =
        window.type == "STATUS_BAR" && window.height > shown.maxOf { it.height } / 2

    /** The windows of [list] that are on the screen, from the topmost one down. */
    internal fun shown(list: String): List<ScreenWindow> =
        list.split(Regex("""\n(?=\s*Window #\d+ )""")).mapNotNull { part ->
            fun find(what: Regex) = what.find(part)?.groupValues
            val name = find(title)?.get(1) ?: return@mapNotNull null
            if ("isOnScreen=true" !in part || "isVisible=true" !in part) return@mapNotNull null
            val rows = find(frame)?.let { (_, top, bottom) -> bottom.toInt() - top.toInt() } ?: 0
            ScreenWindow(name, find(owner)?.get(1).orEmpty(), find(type)?.get(1).orEmpty(), rows)
        }
}
