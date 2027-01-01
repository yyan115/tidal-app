package io.github.yyan115.opentune

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/**
 * An app that a test uses as its listener does, without a way into its code. What is on the screen
 * is read from what Android tells a screen reader, and it is pressed with touches. Nothing of the
 * app has to be made for the test, so it works with the app that is released.
 */
class AppFromOutside(val name: String) {
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation.apply {
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
    }

    /** One thing on the screen: what a screen reader says for it, and where it is. */
    class Thing(val label: String, val place: Rect, val node: AccessibilityNodeInfo) {
        override fun toString() = "$label $place"
    }

    @IgnorableReturnValue
    fun shell(command: String): String = ScreenOverride.shell(command).trim()

    /** Opens the app as its icon does. */
    fun open() {
        val answer = shell(
            "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                "-n $name/io.github.yyan115.opentune.MainActivity"
        )
        check("Error" !in answer) { "The app did not open: $answer" }
    }

    /**
     * Takes the app back to the day of its installation. Android 17 closes the screens of the app
     * a moment later, and it would close one that opens meanwhile as well.
     */
    fun clear() {
        check(shell("pm clear $name") == "Success") { "The data of the app stay" }
        waitUntil("The screens of the app are gone") {
            "$name/" !in shell("dumpsys activity recents")
        }
    }

    /**
     * Everything that can be read in the windows of the apps, from the top one to the lowest. The
     * bars of Android and the keyboard are left out, because they show words of their own.
     */
    fun things(): List<Thing> = buildList {
        forgetTheScreen()
        automation.windows.filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .mapNotNull { it.root }.filter { it.packageName != "com.android.systemui" }
            .forEach { collect(it) }
    }

    /**
     * The test keeps what it has read until Android tells it of a change, and a message of the app
     * that had gone stayed for minutes. So every look asks the app anew.
     */
    private fun forgetTheScreen() {
        if (Build.VERSION.SDK_INT >= 34) {
            val _ = automation.clearCache()
        } else {
            automation.serviceInfo = automation.serviceInfo
        }
    }

    private fun MutableList<Thing>.collect(node: AccessibilityNodeInfo) {
        if (!node.isVisibleToUser) return
        val place = Rect().also(node::getBoundsInScreen)
        listOfNotNull(node.text, node.contentDescription, node.stateDescription())
            .map { it.toString() }.filter { it.isNotBlank() }.distinct()
            .forEach { add(Thing(it, place, node)) }
        for (index in 0 until node.childCount) node.getChild(index)?.let { collect(it) }
    }

    private fun AccessibilityNodeInfo.stateDescription() =
        if (Build.VERSION.SDK_INT >= 30) stateDescription else null

    fun find(label: Regex): Thing? = things().firstOrNull { label.matches(it.label) }

    fun find(label: String): Thing? = find(Regex.fromLiteral(label))

    /** Waits until [met] is true, and says what the screen shows when it stays false. */
    fun waitUntil(what: String, seconds: Int = 30, met: () -> Boolean) =
        waitUntil({ what }, seconds, met)

    /** The same with words that name what was seen last. */
    fun waitUntil(what: () -> String, seconds: Int = 30, met: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (!met()) {
            if (SystemClock.elapsedRealtime() > end) {
                throw AssertionError(
                    "${what()}: not within $seconds s. The screen shows ${shown()}"
                )
            }
            Thread.sleep(POLL_MS)
        }
    }

    fun waitFor(label: Regex, seconds: Int = 30): Thing {
        var found: Thing? = null
        waitUntil("'$label' on the screen", seconds) {
            found = find(label)
            found != null
        }
        return checkNotNull(found)
    }

    fun waitFor(label: String, seconds: Int = 30) = waitFor(Regex.fromLiteral(label), seconds)

    /**
     * Touches the thing with [label] once it stands still. A list that still moves and a dialog
     * that still takes its place would get the touch somewhere else.
     */
    fun press(label: Regex, seconds: Int = 30) {
        var place = waitFor(label, seconds).place
        var still = 0
        waitUntil("'$label' stands still", seconds) {
            val now = find(label)?.place
            still = if (now == place) still + 1 else 0
            now?.let { place = it }
            still == STILL
        }
        Log.i(TAG, "press $label at $place")
        touch(place.exactCenterX(), place.exactCenterY())
    }

    fun press(label: String, seconds: Int = 30) = press(Regex.fromLiteral(label), seconds)

    /** Opens the page of a tab, which is the lowest thing with its name. */
    fun tab(label: String) {
        val _ = waitFor(label)
        val place = things().filter { it.label == label }.maxBy { it.place.bottom }.place
        Log.i(TAG, "press the tab $label at $place")
        touch(place.exactCenterX(), place.exactCenterY())
    }

    /** Touches the seek bar of the open player at [part] of its length. */
    fun touchTheSeekBar(part: Float) {
        var bar: AccessibilityNodeInfo? = null
        waitUntil("The seek bar") {
            forgetTheScreen()
            bar = automation.windows.mapNotNull { it.root }
                .firstNotNullOfOrNull { first(it) { node -> node.rangeInfo != null } }
            bar != null
        }
        val place = Rect().also(checkNotNull(bar)::getBoundsInScreen)
        touch(place.left + place.width() * part, place.exactCenterY())
    }

    /** The first node at or below [node] that is [wanted]. */
    private fun first(
        node: AccessibilityNodeInfo,
        wanted: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? = node.takeIf(wanted)
        ?: (0 until node.childCount).firstNotNullOfOrNull { index ->
            node.getChild(index)?.let { first(it, wanted) }
        }

    fun touch(x: Float, y: Float) = swipe(x, y, x, y, TOUCH_MS)

    /**
     * Moves a finger from one place to another. Each event carries the moment at which it happens,
     * and Android hands it to the app at that moment.
     */
    fun swipe(fromX: Float, fromY: Float, toX: Float, toY: Float, ms: Long) {
        val down = SystemClock.uptimeMillis()
        // The picker of Android takes nothing else than a finger for a touch.
        val finger = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )
        fun send(action: Int, after: Long) {
            val part = after.toFloat() / ms
            val place = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = fromX + (toX - fromX) * part
                    y = fromY + (toY - fromY) * part
                    pressure = 1f
                    size = 1f
                }
            )
            val event = MotionEvent.obtain(
                down, down + after, action, 1, finger, place, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0
            )
            check(automation.injectInputEvent(event, true)) { "A touch did not arrive" }
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0)
        for (after in STEP_MS until ms step STEP_MS) send(MotionEvent.ACTION_MOVE, after)
        send(MotionEvent.ACTION_UP, ms)
    }

    /** Moves the list up until the thing with [label] is there. */
    fun scrollTo(label: String, times: Int = 12) {
        val screen = Rect()
        waitUntil("A window of the app") {
            automation.rootInActiveWindow?.getBoundsInScreen(screen) != null
        }
        repeat(times) {
            val found = find(label)?.place
            if (found != null && found.bottom < screen.bottom * 0.8f) return
            swipe(
                screen.exactCenterX(),
                screen.height() * 0.7f,
                screen.exactCenterX(),
                screen.height() * 0.35f,
                400
            )
        }
        val _ = waitFor(label, 2)
    }

    /**
     * Writes [text] into the field that has the focus, one letter after another. Each waits until
     * the field shows the one before, as the eyes of a listener do. A whole text at once came out
     * of the keyboard of Android 10 with its letters in another order.
     */
    fun type(text: String) {
        waitUntil("A field for '$text'") {
            automation.windows.mapNotNull { it.root }.any { root ->
                root.packageName == name && first(root) { it.isEditable && it.isFocused } != null
            }
        }
        for (end in 1..text.length) {
            shell("input text ${text[end - 1].toString().replace(" ", "%s")}")
            val _ = waitFor(text.take(end))
        }
    }

    fun back() {
        shell("input keyevent KEYCODE_BACK")
    }

    /** How many points of the screen have a colour that is [wanted]. */
    fun points(wanted: (red: Int, green: Int, blue: Int) -> Boolean): Int {
        val picture = checkNotNull(DisplayPicture.asItIs()) { "No picture of the screen" }
        val points = picture.copy(Bitmap.Config.ARGB_8888, false)
        val row = IntArray(points.width)
        val found = (0 until points.height).sumOf { y ->
            points.getPixels(row, 0, points.width, 0, y, points.width, 1)
            row.count { wanted(Color.red(it), Color.green(it), Color.blue(it)) }
        }
        picture.recycle()
        points.recycle()
        return found
    }

    fun shown(): String = things().joinToString(" | ") { it.toString() }

    /** Keeps a picture of the screen for the report of the run, and writes its words to the log. */
    fun keep(title: String) {
        Log.i(TAG, "$title: ${shown()}")
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let(::File) ?: return
        val picture = DisplayPicture.asItIs() ?: return
        File(folder.apply { mkdirs() }, "release-app-${SystemClock.uptimeMillis()}-$title.png")
            .outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        picture.recycle()
    }

    private companion object {
        const val TAG = "AppFromOutside"
        const val POLL_MS = 150L

        /** How many looks in a row find a thing at the same place before it is pressed. */
        const val STILL = 3
        const val TOUCH_MS = 60L
        const val STEP_MS = 15L
    }
}
