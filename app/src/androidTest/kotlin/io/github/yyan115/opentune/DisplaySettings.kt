package io.github.yyan115.opentune

import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/**
 * The settings of the phone that a test changes and that decide what is on the screen: the way the
 * screen is turned, when it goes off, the text size, what lies at its edges, day or night, and
 * the messages of other apps that rise over it. All of them are put back when the test ends, also
 * when it fails, and a setting that does not come back is a failure of its own.
 *
 * [command] runs a command on the phone and gives its output. A change that the phone has not taken
 * after [waitMs] fails, and so does a phone without a window with the focus after [focusWaitMs].
 * [settle] makes a change and waits until the bars of the system are done with it.
 */
class DisplaySettings(
    private val command: (String) -> String = ScreenOverride::shell,
    private val waitMs: Long = WAIT_MS,
    private val focusWaitMs: Long = waitMs,
    private val settle: (change: () -> Unit) -> Unit = SystemBarWindows::settleAfter
) : ExternalResource() {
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

    companion object {
        /**
         * Whether Android can draw the camera of [Edge.CAMERA]. The system interface of Android 12
         * ends with a NullPointerException in ScreenDecorations when it is there, starts again and
         * ends again, about once a second. Android takes the screen of the app away for a moment
         * each time, so the test fails, and it can go on after the camera is off.
         */
        val hasCamera = Build.VERSION.SDK_INT != Build.VERSION_CODES.S

        /**
         * Why this screen must not get the [Edge.BUTTONS], or null when it can. They would be on
         * the taskbar of the launcher here, and no test can see the app behind them. The launcher
         * of Android 13 also ends with a division by zero while it makes room for them on a
         * foldable (DeviceProfile.calculateHotseatBorderSpace). It starts again and ends again, and
         * no screen of the app closes until the buttons are off.
         */
        val noButtons: String?
            get() =
                BottomStrip.coveredBy(Build.VERSION.SDK_INT, ScreenOverride.now().smallestWidthDp)

        private const val WAIT_MS = 15_000L

        /**
         * Whether the display changed since a screen of a test ended last: the night, an edge, the
         * size of the text or the turn. Android is at work on such a change for a while, and
         * [DirectActivityInvoker] ends the next screen with care.
         */
        @Volatile private var changedSinceAScreenEnded = false

        /** Says so once, for the screen that ends now. */
        fun takeTheChange() = changedSinceAScreenEnded.also { changedSinceAScreenEnded = false }

        /** A turn, an edge and the night can change once more a moment after they are back. */
        private const val STAYS = 5

        /** The settings, each with the value that Android takes when it is not set. */
        private val names = mapOf(
            "system accelerometer_rotation" to "0",
            "system user_rotation" to "0",
            "system font_scale" to "1.0",
            POP_UPS to "1",
            STAYS_ON to "0",
            TURNS_OFF to "60000"
        )
        private val kinds = Edge.entries.map { it.overlay.substringBeforeLast('.') }.distinct()

        private const val POP_UPS = "global heads_up_notifications_enabled"

        /** Whether the screen stays on while the phone is charged. */
        private const val STAYS_ON = "global stay_on_while_plugged_in"
        private const val TURNS_OFF = "system screen_off_timeout"

        /** The settings that the bars of the system do not follow. */
        private val unseenByTheBars = setOf(POP_UPS, STAYS_ON, TURNS_OFF)

        /** The value of the setting navigation_mode while the phone is used with gestures. */
        private const val GESTURE_MODE = "2"

        /** An overlay of Android that changes nothing but resources, on Android 14 and later. */
        const val RESOURCES = "com.android.role.notes.enabled"
    }

    private var settings = emptyMap<String, String>()
    private var overlays = emptySet<String>()
    private var mode = ""
    private var night = ""
    private var turned = 0
    private var canBeOff = false
    private var otherResources = false

    /** How often in a row the settings have to be back. One that comes back at once needs one. */
    private var looks = 1

    /** Whether the test changed what is on the display. */
    private var changedTheDisplay = false
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @IgnorableReturnValue
    private fun shell(text: String) = command(text).trim()

    /** The value of a setting, or "null" when it is not set. */
    private fun get(name: String) = shell("settings get $name")

    private fun put(name: String, value: String) {
        shell("settings put $name $value")
    }

    /** The mode of the navigation, which Android changes a moment after the overlay. */
    private fun mode() = get("secure navigation_mode")

    /** Day or night, in the word that the same command takes, as in "Night mode: no". */
    private fun night() = shell("cmd uimode night").substringAfter(':').trim()

    /** The quarters by which the screen is turned. */
    fun quarters() = instrumentation.targetContext
        .getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).rotation

    /** The overlays of the edges that are on. */
    private fun shown(): Set<String> = shell("cmd overlay list android").lines().filter { line ->
        line.startsWith("[x]") && kinds.any { it in line }
    }.map { it.substringAfter("[x]").trim() }.toSet()

    override fun before() {
        changedSinceAScreenEnded = false
        settings = names.keys.associateWith(::get)
        overlays = shown()
        mode = mode()
        night = night()
        turned = quarters()
    }

    override fun after() {
        try {
            putBackUntilItStays()
        } finally {
            if (canBeOff) shell("input keyevent KEYCODE_WAKEUP")
        }
        if (changedTheDisplay) awaitAWindowWithTheFocus()
    }

    /**
     * The bar of Android locks the screen again when it turns back, a moment after the turn. So
     * what changed is put back until it stays.
     */
    private fun putBackUntilItStays() {
        var end: Long? = null
        var same = 0
        while (same < looks) {
            val left = changed()
            if (left.isEmpty()) {
                same++
            } else {
                same = 0
                // On a slow phone the first putting back can take the whole time, so the limit
                // counts from its end, and only a look after it can fail.
                end?.let {
                    check(System.currentTimeMillis() < it) {
                        "The test left the display changed: $left"
                    }
                }
                putBack()
                if (end == null) end = System.currentTimeMillis() + waitMs
            }
            if (same < looks) Thread.sleep(100)
        }
    }

    /**
     * Android 15 can be left without a window that has the focus by a screen that ends in the
     * middle of a change of the display. Every later key is lost then, and the display can stay
     * black, so the test that changed the display fails here and not one of those after it.
     */
    private fun awaitAWindowWithTheFocus() {
        val end = System.currentTimeMillis() + focusWaitMs
        while (shell("dumpsys window displays").lines().none {
                "mCurrentFocus=" in it && "mCurrentFocus=null" !in it
            }
        ) {
            check(System.currentTimeMillis() < end) {
                "No window has the focus after the change of the display"
            }
            Thread.sleep(100)
        }
    }

    private fun noteAChange() {
        changedTheDisplay = true
        changedSinceAScreenEnded = true
    }

    /**
     * Makes the changes back that are needed, one at a time, and waits after each one until the
     * bars of the system are done with it. The system interface of Android 12 ends when a change
     * takes its bar away before the bar has read the change before. The turn comes first, because
     * the bars are judged on the screen that is not turned. The edges come last, so that the size
     * of the text and the night are back also when the system interface takes none of them. Each
     * change is made also after one failed, and the first failure is thrown.
     */
    private fun putBack() {
        noteAChange()
        var failure: Throwable? = null
        fun attempt(change: () -> Unit) {
            val _ = runCatching(change).onFailure { failure = failure ?: it }
        }
        if (quarters() != turned) attempt { settle { turn(turned) } }
        settings.filter { (name, value) -> !isAsBefore(name, value) }.forEach { (name, value) ->
            val back = {
                if (value == "null") shell("settings delete $name") else put(name, value)
                Unit
            }
            attempt { if (name in unseenByTheBars) back() else settle(back) }
        }
        if (night() != night) attempt { settle { shell("cmd uimode night $night") } }
        if (otherResources) attempt { settle { change("disable $RESOURCES") } }
        // The camera comes last, because nothing tells when the system interface has taken it.
        (overlays - shown()).sortedBy { it == Edge.CAMERA.overlay }
            .forEach { attempt { settle { change("enable-exclusive --category $it") } } }
        (shown() - overlays).sortedBy { it == Edge.CAMERA.overlay }
            .forEach { attempt { settle { change("disable $it") } } }
        failure?.let { throw it }
    }

    private fun isAsBefore(name: String, before: String): Boolean {
        val now = get(name)
        return now == before || (before == "null" && now == names[name])
    }

    /** What is not as the test found it. */
    private fun changed(): List<String> = buildList {
        settings.forEach { (name, before) ->
            if (!isAsBefore(name, before)) add("$name is ${get(name)} and was $before")
        }
        quarters().let { if (it != turned) add("the screen is turned by $it and was by $turned") }
        shown().let { if (it != overlays) add("the overlays are $it and were $overlays") }
        mode().let { if (it != mode) add("the navigation is in mode $it and was in $mode") }
        night().let { if (it != night) add("the night mode is $it and was $night") }
        if (otherResources && "[x] $RESOURCES" in shell("cmd overlay list android")) {
            add("the overlay $RESOURCES is on")
        }
    }

    /**
     * Changes one overlay of the edges and waits until the system interface has taken it.
     *
     * The system interface of Android 11 looks at the edges each time that an overlay changed. When
     * it finds the gestures on the screen and their overlay off, it switches the overlay on again.
     * It finds that when the overlay goes while it has yet to look at the change before, so the
     * changes come one at a time.
     */
    private fun change(command: String) {
        shell("cmd overlay $command")
        val end = System.currentTimeMillis() + waitMs
        while ((Edge.GESTURES.overlay in shown()) != (mode() == GESTURE_MODE)) {
            check(System.currentTimeMillis() < end) {
                "The system interface did not take the change: $command"
            }
            Thread.sleep(50)
        }
    }

    /**
     * Puts the [edge] on the screen, in the place of the others of its kind, and waits until the
     * bars of the system are done with it.
     *
     * The change of the navigation reaches the bar of Android 12 as a message of its own. When the
     * next change of the screen, such as the night, takes that bar away before it has read the
     * message, the system interface ends with a NullPointerException in NavigationBar and starts
     * again, and Android takes the screen of the app away for a moment.
     */
    fun show(edge: Edge) {
        looks = STAYS
        check(edge != Edge.CAMERA || hasCamera) { "Android 12 crashes with this camera" }
        if (edge == Edge.BUTTONS) noButtons?.let { error(it) }
        if (edge == Edge.CAMERA) show(Edge.GESTURES)
        if (edge.overlay in shown()) return
        noteAChange()
        SystemBarWindows.settleAfter {
            change("enable-exclusive --category ${edge.overlay}")
            check(edge.overlay in shown()) { "Android has no overlay ${edge.overlay}" }
        }
    }

    /** Turns the screen by a number of quarters and keeps it there. */
    fun turn(rotation: Int) {
        looks = STAYS
        noteAChange()
        val taken = instrumentation.uiAutomation.setRotation(rotation)
        check(taken) { "Android did not take the turn to $rotation" }
    }

    /** Sets the size of the text, such as "1.3". */
    fun scale(scale: String) {
        noteAChange()
        put("system font_scale", scale)
    }

    /** Makes it night on the phone, or day. A theme that follows the phone changes with it. */
    fun night(on: Boolean) {
        looks = STAYS
        noteAChange()
        shell("cmd uimode night ${if (on) "yes" else "no"}")
    }

    /**
     * Gives the phone other resources of the system, as Android 16 does with its colours a minute
     * or two after the start of an emulator. Nothing else of the configuration changes.
     */
    fun otherResources() {
        noteAChange()
        otherResources = true
        settle { change("enable $RESOURCES") }
    }

    /**
     * Lets the screen turn off after a time without a touch, also while the phone is charged. Ten
     * seconds is the shortest time that Android takes.
     */
    fun turnsOffAfter(milliseconds: Int) {
        canBeOff = true
        put(STAYS_ON, "0")
        put(TURNS_OFF, "$milliseconds")
    }

    /**
     * Keeps the messages of other apps and of the system from rising over the top of the screen,
     * where they hide a text that the test looks at.
     */
    fun noPopUps() = put(POP_UPS, "0")
}
