package io.github.yyan115.opentune

import android.hardware.display.DisplayManager
import android.view.Display
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/**
 * The settings of the display that a test changes: the way the screen is turned, the size of the
 * text and what lies at the edges of the screen. All of them are put back when the test ends, also
 * when it fails, and a setting that does not come back is a failure of its own.
 */
class DisplaySettings : ExternalResource() {
    /** What lies at an edge of the screen, with the overlay of Android that puts it there. */
    enum class Edge(val overlay: String) {
        BUTTONS("com.android.internal.systemui.navbar.threebutton"),
        GESTURES("com.android.internal.systemui.navbar.gestural"),

        /**
         * The cutout of a camera in the middle of the top edge, for phones that have none. Nothing
         * else is at a side of the screen then.
         */
        CAMERA("com.android.internal.display.cutout.emulation.tall")
    }

    private companion object {
        const val WAIT_MS = 15_000L

        /** The settings, each with the value that Android takes when it is not set. */
        val names = mapOf(
            "system accelerometer_rotation" to "0",
            "system user_rotation" to "0",
            "system font_scale" to "1.0"
        )
        val kinds = Edge.entries.map { it.overlay.substringBeforeLast('.') }.distinct()
    }

    private var settings = emptyMap<String, String>()
    private var overlays = emptySet<String>()
    private var mode = ""
    private var turned = 0
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @IgnorableReturnValue
    private fun shell(command: String) = ScreenOverride.shell(command).trim()

    /** The value of a setting, or "null" when it is not set. */
    private fun get(name: String) = shell("settings get $name")

    private fun put(name: String, value: String) {
        shell("settings put $name $value")
    }

    /** The mode of the navigation, which Android changes a moment after the overlay. */
    private fun mode() = get("secure navigation_mode")

    /** The quarters by which the screen is turned. */
    private fun quarters() = instrumentation.targetContext
        .getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).rotation

    /** The overlays of the edges that are on. */
    private fun shown(): Set<String> = shell("cmd overlay list android").lines().filter { line ->
        line.startsWith("[x]") && kinds.any { it in line }
    }.map { it.substringAfter("[x]").trim() }.toSet()

    override fun before() {
        settings = names.keys.associateWith(::get)
        overlays = shown()
        mode = mode()
        turned = quarters()
    }

    override fun after() {
        overlays.forEach { shell("cmd overlay enable-exclusive --category $it") }
        (shown() - overlays).forEach { shell("cmd overlay disable $it") }
        // The bar of Android locks the screen again when it turns back, a moment after the turn. So
        // what changed is put back until it stays.
        val end = System.currentTimeMillis() + WAIT_MS
        var same = 0
        while (same < 5) {
            val left = changed()
            check(System.currentTimeMillis() < end) { "The test left the display changed: $left" }
            if (left.isEmpty()) {
                same++
            } else {
                same = 0
                putBack()
            }
            Thread.sleep(100)
        }
    }

    private fun putBack() {
        if (quarters() != turned) turn(turned)
        settings.forEach { (name, value) ->
            if (value == "null") shell("settings delete $name") else put(name, value)
        }
    }

    /** What is not as the test found it. */
    private fun changed(): List<String> = buildList {
        settings.forEach { (name, before) ->
            val now = get(name)
            val same = now == before || (before == "null" && now == names[name])
            if (!same) add("$name is $now and was $before")
        }
        quarters().let { if (it != turned) add("the screen is turned by $it and was by $turned") }
        shown().let { if (it != overlays) add("the overlays are $it and were $overlays") }
        mode().let { if (it != mode) add("the navigation is in mode $it and was in $mode") }
    }

    /** Puts the [edge] on the screen, in the place of the others of its kind. */
    fun show(edge: Edge) {
        if (edge == Edge.CAMERA) show(Edge.GESTURES)
        if (edge.overlay in shown()) return
        shell("cmd overlay enable-exclusive --category ${edge.overlay}")
        check(edge.overlay in shown()) { "Android has no overlay ${edge.overlay}" }
    }

    /** Turns the screen by a number of quarters and keeps it there. */
    fun turn(rotation: Int) {
        val taken = instrumentation.uiAutomation.setRotation(rotation)
        check(taken) { "Android did not take the turn to $rotation" }
    }

    /**
     * Asks again for a turn that did not bring the edge that was asked for. Android 10 forgets a
     * turn while it changes the edge, and it can show a new camera only with the next turn. So a
     * screen that is turned already turns back first, and the call after that turns it again.
     */
    fun turnAgain(rotation: Int) = turn(if (quarters() == rotation) 0 else rotation)

    /** Sets the size of the text, such as "1.3". */
    fun scale(scale: String) = put("system font_scale", scale)
}
