package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.DisplaySettings.Edge
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * With the phone on its side, the three buttons of Android or the camera lie at the left or the
 * right edge of the screen. No control of the app lies under them on either side, and the labels of
 * the rail are whole. The camera is the cutout that Android draws for developers, so this holds on
 * a device without a navigation bar too, such as the emulators of the checks. The tests save a
 * picture of each screen in the folder of the test output.
 */
// Fixes: Buttons under the system buttons and cut navigation labels with the phone on its side
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SystemBarsTest {
    @get:Rule(order = -4)
    val display = DisplaySettings()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val tidal = FakeTidal().apply {
        // Home shows its card of the last song and no rows, and no message of a page that is not
        // found. The pages are set before the screen starts, which asks for them.
        pages = { path, _ ->
            """{"title":"Home","rows":[]}""".takeIf {
                path in listOf("pages/for_you", "pages/home")
            }
        }
    }

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val song = File(instrumentation.targetContext.filesDir, "bars.flac")

    @After fun removeTheSong() {
        song.delete()
    }

    private fun start() {
        tidal.logs = { false }
        compose.runOnIdle {
            model.settings {
                it.copy(
                    theme = "light",
                    welcomeDone = true,
                    setupPending = false,
                    offline = false
                )
            }
        }
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            song.outputStream().use(input::copyTo)
        }
        val track = Track(
            "local:bars",
            "Give Life Back to Music",
            "Daft Punk",
            "Random Access Memories",
            durationMs = 30_000,
            localUri = Uri.fromFile(song).toString(),
            quality = "FLAC · 16-bit · 44.1 kHz"
        )
        app.library.save(track)
        app.library.played(track)
        // The navigation shows once the account is read.
        compose.waitUntilDisplayed(hasTestTag("nav-home"), 20_000)
        compose.awaitThePlayer(model)
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(15_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(15_000) { !model.state.value.playback.playing }
    }

    /** The screen as a listener sees it, with every part that the system draws over it. */
    private fun picture(name: String) {
        val _ = QuietScreen.settle(250, 5_000)
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (
            output?.let(::File) ?: File(compose.activity.getExternalFilesDir(null), "bars")
            ).apply { mkdirs() }
        val bitmap = DisplayPicture.asItIs() ?: return
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun insets(types: Int): Insets =
        ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.getInsets(types)
            ?: Insets.NONE

    private val covering =
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()

    /** The part of the screen that no bar and no camera covers. */
    private fun safeArea(): Rect {
        val view = compose.activity.window.decorView
        val insets = insets(covering)
        val at = IntArray(2).also(view::getLocationOnScreen)
        return Rect(
            at[0] + insets.left,
            at[1] + insets.top,
            at[0] + view.width - insets.right,
            at[1] + view.height - insets.bottom
        )
    }

    private fun name(node: SemanticsNode): String = node.config.getOrNull(
        SemanticsProperties.TestTag
    ) ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString() ?: "a control"

    /** Every control that reacts to a touch and lies, even in part, outside the safe area. */
    private fun outside(): List<String> {
        val controls = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        // The window is read after the wait of the line above, so both readings are of one screen.
        val safe = safeArea()
        return controls.mapNotNull { node ->
            // The player is a window of its own, which Android 10 puts beside the camera.
            val bounds = node.boundsInWindow.translate(
                node.positionOnScreen - node.positionInWindow
            )
            if (bounds.width <= 0f || bounds.height <= 0f) return@mapNotNull null
            if (bounds.left < safe.left - 1 || bounds.right > safe.right + 1 ||
                bounds.top < safe.top - 1 || bounds.bottom > safe.bottom + 1
            ) {
                "${name(node)} $bounds outside $safe"
            } else {
                null
            }
        }
    }

    /** The labels of the navigation that Android had to cut or wrap, as their text. */
    private fun cutLabels(): List<String> =
        listOf("home", "search", "library", "device").flatMap { tag ->
            compose.onAllNodes(
                hasAnyAncestor(hasTestTag("nav-$tag")) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = true
            ).fetchSemanticsNodes().mapNotNull { node ->
                val results = mutableListOf<TextLayoutResult>()
                val _ = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)
                    ?.action?.invoke(results)
                val layout = results.firstOrNull() ?: return@mapNotNull null
                val text = layout.layoutInput.text.text
                text.takeIf { layout.getLineEnd(0, visibleEnd = true) < text.length }
            }
        }

    /**
     * What [find] still finds once the screen has come to rest. A window learns of a new bar a
     * moment before its controls move, so what is found is looked for again. Android 12L took more
     * than three seconds for that after a turn.
     */
    private fun lasting(find: () -> List<String>): List<String> {
        val _ = runCatching { compose.waitUntil(15_000) { find().isEmpty() } }
        return find()
    }

    /** What Android tells the app about the screen and its edges. */
    private inner class Told {
        private val config = compose.activity.resources.configuration

        // The window of an activity that is built again has no display for a moment.
        private val rotation: Int? = compose.activity.window.decorView.display?.rotation
        private val buttons = insets(WindowInsetsCompat.Type.tappableElement())

        // At 270 degrees, Android 10 tells of the camera as a part of the bars.
        private val covered = insets(covering)

        /**
         * The quarters by which the screen of the app is turned, or null while its form and the
         * display do not agree.
         */
        val turned: Int? = rotation?.takeIf {
            (config.screenWidthDp > config.screenHeightDp) == (it % 2 != 0)
        }

        /**
         * Whether the screen is turned to [wanted] and has the [edge] where Android puts it on a
         * phone. The top of the phone, with its camera, is at the left of the screen at 90 degrees
         * and at the right at 270 degrees, and the three buttons are at the other end. The strip
         * for the gestures stays at the bottom, and touches in it reach the app.
         */
        fun has(edge: Edge, wanted: Int): Boolean {
            if (turned != wanted) return false
            return when (edge) {
                Edge.CAMERA -> if (wanted == 1) covered.left > 0 else covered.right > 0

                Edge.BUTTONS -> when (wanted) {
                    0 -> buttons.bottom > 0
                    1 -> buttons.right > 0
                    else -> buttons.left > 0
                }

                Edge.GESTURES ->
                    covered.bottom > 0 &&
                        buttons.left + buttons.right + buttons.bottom == 0
            }
        }

        override fun toString() = "a screen of ${config.screenWidthDp} by " +
            "${config.screenHeightDp} dp, turned by $rotation quarters, covered $covered, " +
            "buttons $buttons"
    }

    private fun turnTo(rotation: Int, edge: Edge) {
        display.show(edge)
        val degrees = rotation * 90
        val turn = ScreenTurn(rotation, display::turn, display::quarters, SystemClock::uptimeMillis)
        try {
            compose.waitUntil(20_000) {
                val told = Told()
                turn.arrived(told.turned, told.has(edge, rotation))
            }
        } catch (late: ComposeTimeoutException) {
            throw AssertionError("No $edge at $degrees degrees. The app has ${Told()}", late)
        }
        // The activity is built again when the edge of the screen changes.
        compose.waitUntilDisplayed(hasTestTag("nav-home"))
        // The next change of the screen would take the bar away before the bar has read this one.
        SystemBarWindows.awaitTheMakers()
    }

    private fun screens(rotation: Int, edge: Edge): List<String> {
        val problems = mutableListOf<String>()
        turnTo(rotation, edge)
        fun look(name: String) {
            problems += lasting(::outside).map { "$name at ${rotation * 90} degrees: $it" }
            picture("bars-r${rotation * 90}-${edge.name.lowercase()}-$name")
        }
        compose.onNodeWithTag("nav-home").performClick()
        look("home")
        compose.onNodeWithTag("nav-device").performClick()
        look("on-device")
        compose.onNodeWithContentDescription("Settings").performClick()
        look("settings")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntilDisplayed(hasTestTag("player-container"))
        look("player")
        compose.onNodeWithContentDescription("Close player").performClick()
        compose.waitUntilDisplayed(hasTestTag("mini-player"))
        return problems
    }

    /**
     * The bar of a phone, which moves to a side when the phone is turned. A device whose keys are
     * no part of the screen, such as the emulator of the checks with Android 10, 13 or 17, has no
     * window for a bar in any mode, and a large screen keeps its bar at the bottom.
     */
    private fun needsTheBarOfAPhone() {
        val width = instrumentation.targetContext.resources.configuration.smallestScreenWidthDp
        assumeTrue("The bar of a screen of $width dp stays at the bottom", width < 600)
        fun there() = ScreenOverride.shell("dumpsys window windows").lines().any {
            "Window #" in it && ("NavigationBar" in it || "Taskbar" in it)
        }
        // A phone with keys on the screen has a bar, which can be away for a moment. Android 16
        // has a taskbar also on a phone with keys of its own.
        if (SystemBarWindows.keysOnTheScreen) {
            val end = SystemClock.uptimeMillis() + BAR_LIMIT_MS
            while (!there()) {
                assertTrue("The bar did not come", SystemClock.uptimeMillis() < end)
                Thread.sleep(100)
            }
        } else {
            assumeTrue("This device has no navigation bar", there())
        }
    }

    @Test fun noControlLiesUnderTheThreeButtonsInEveryRotation() {
        needsTheBarOfAPhone()
        start()
        val problems = listOf(0, 1, 3).flatMap { screens(it, Edge.BUTTONS) }
        assertTrue("Controls under the three buttons: $problems", problems.isEmpty())
    }

    @Test fun noControlLiesUnderTheGestureBarInEveryRotation() {
        needsTheBarOfAPhone()
        start()
        val problems = listOf(0, 1, 3).flatMap { screens(it, Edge.GESTURES) }
        assertTrue("Controls under the gesture bar: $problems", problems.isEmpty())
    }

    @Test fun noControlLiesUnderTheCameraOnEitherSide() {
        assumeTrue("Android 12 crashes with a camera", DisplaySettings.hasCamera)
        start()
        val problems = listOf(1, 3).flatMap { screens(it, Edge.CAMERA) }
        assertTrue("Controls under the camera: $problems", problems.isEmpty())
    }

    @Test fun theLabelsOfTheRailAreWhole() {
        start()
        val problems = mutableListOf<String>()
        for (scale in listOf("1.0", "1.3")) {
            display.scale(scale)
            // The activity is built again for the new size of the text.
            compose.waitUntil(10_000) {
                compose.activity.resources.configuration.fontScale == scale.toFloat()
            }
            // The camera is at the side that is away from the rail. Android 12 has none here, and
            // the strip for the gestures is at the bottom.
            turnTo(3, if (DisplaySettings.hasCamera) Edge.CAMERA else Edge.GESTURES)
            problems += lasting(::cutLabels).map { "$it at the text size $scale" }
            picture("rail-scale-$scale")
        }
        assertTrue("Labels that are cut: $problems", problems.isEmpty())
    }

    private companion object {
        /** The time in which the bar of a phone with keys on the screen shows. */
        const val BAR_LIMIT_MS = 15_000L
    }
}
