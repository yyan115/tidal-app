package io.github.yyan115.opentune

import android.graphics.Rect
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * With the phone on its side, the three buttons of Android or the cutout of the camera lie at one
 * edge of the screen. No control of the app lies under them on either side, and the labels of the
 * rail are whole. The test turns the screen and changes the navigation and the size of the text,
 * and puts back what it found. It saves a picture of each screen in the folder of the test output.
 */
// Fixes: Buttons under the system buttons and cut navigation labels with the phone on its side
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SystemBarsTest {
    /** The settings of the display that a test changes, put back when the test ends. */
    class DisplaySettings : ExternalResource() {
        private var navigation = ""
        private var automatic = ""
        private var rotation = ""
        private var fontScale = ""

        override fun before() {
            navigation = get("secure navigation_mode")
            automatic = get("system accelerometer_rotation")
            rotation = get("system user_rotation")
            fontScale = get("system font_scale")
        }

        override fun after() {
            if (navigation.isNotEmpty()) {
                navigate(navigation == "0")
                // Android changes the setting a moment after the overlay, and the next test reads
                // it.
                val end = System.currentTimeMillis() + 15_000
                while (get("secure navigation_mode") != navigation &&
                    System.currentTimeMillis() < end
                ) {
                    Thread.sleep(250)
                }
            }
            put("system accelerometer_rotation", automatic)
            put("system user_rotation", rotation)
            put("system font_scale", fontScale)
        }

        private fun get(name: String) = ScreenOverride.shell("settings get $name").trim().takeIf {
            it != "null"
        } ?: ""

        private fun put(name: String, value: String) {
            if (value.isNotEmpty()) ScreenOverride.shell("settings put $name $value")
        }

        fun navigate(buttons: Boolean) {
            val kind = if (buttons) "threebutton" else "gestural"
            ScreenOverride.shell(
                "cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.$kind"
            )
        }

        fun turn(rotation: Int) {
            put("system accelerometer_rotation", "0")
            put("system user_rotation", rotation.toString())
        }

        fun scale(scale: String) = put("system font_scale", scale)
    }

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
        val file = File(app.filesDir, "bars.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        val track = Track(
            "local:bars",
            "Give Life Back to Music",
            "Daft Punk",
            "Random Access Memories",
            durationMs = 30_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "FLAC · 16-bit · 44.1 kHz"
        )
        app.library.played(track)
        // The navigation shows once the account is read.
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("nav-home").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(15_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(15_000) { !model.state.value.playback.playing }
    }

    /** The screen as a listener sees it, with every part that the system draws over it. */
    private fun picture(name: String) {
        compose.waitForIdle()
        Thread.sleep(800)
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(250, 5_000)
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (
            output?.let(::File) ?: File(compose.activity.getExternalFilesDir(null), "bars")
            ).apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun safeArea(): Rect {
        val view = compose.activity.window.decorView
        val insets = ViewCompat.getRootWindowInsets(view)!!.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        return Rect(insets.left, insets.top, view.width - insets.right, view.height - insets.bottom)
    }

    private fun name(node: SemanticsNode): String = node.config.getOrNull(
        SemanticsProperties.TestTag
    ) ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString() ?: "a control"

    /** Every control that reacts to a touch and lies, even in part, outside the safe area. */
    private fun outside(): List<String> {
        val safe = safeArea()
        return compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().mapNotNull { node ->
            val bounds = node.boundsInWindow
            if (bounds.width <= 0f || bounds.height <= 0f) return@mapNotNull null
            if (bounds.left < safe.left - 1 || bounds.right > safe.right + 1 ||
                bounds.top < safe.top - 1 || bounds.bottom > safe.bottom + 1
            ) {
                "${name(node)} $bounds"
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
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                val layout = results.firstOrNull() ?: return@mapNotNull null
                val text = layout.layoutInput.text.text
                text.takeIf { layout.getLineEnd(0, visibleEnd = true) < text.length }
            }
        }

    private fun turnTo(rotation: Int, buttons: Boolean) {
        display.navigate(buttons)
        display.turn(rotation)
        val wanted = rotation == 1 || rotation == 3
        compose.waitUntil(20_000) {
            val config = compose.activity.resources.configuration
            val view = compose.activity.window.decorView
            val insets = ViewCompat.getRootWindowInsets(view)?.getInsets(
                WindowInsetsCompat.Type.navigationBars()
            )
            val sideButtons = insets != null && (insets.left > 0 || insets.right > 0)
            (config.screenWidthDp > config.screenHeightDp) == wanted &&
                (!wanted || sideButtons == buttons)
        }
        // The system draws its bars again after a turn of the screen.
        Thread.sleep(1_500)
        compose.waitForIdle()
    }

    private fun screens(prefix: String): List<String> {
        val problems = mutableListOf<String>()
        fun look(name: String) {
            picture("$prefix-$name")
            problems += outside().map { "$name: $it" }
        }
        compose.onNodeWithTag("nav-home").performClick()
        look("home")
        compose.onNodeWithTag("nav-device").performClick()
        look("on-device")
        compose.onNodeWithContentDescription("Settings").performClick()
        look("settings")
        compose.onNodeWithContentDescription("Back").performClick()
        return problems
    }

    @Test fun noControlLiesUnderTheSystemBarsInEveryRotation() {
        start()
        val problems = mutableListOf<String>()
        for (buttons in listOf(true, false)) {
            for (rotation in listOf(0, 1, 3)) {
                val kind = if (buttons) "buttons" else "gestures"
                turnTo(rotation, buttons)
                problems += screens("bars-r${rotation * 90}-$kind").map {
                    "Rotation ${rotation * 90} with $kind, $it"
                }
            }
        }
        turnTo(0, true)
        assertTrue("Controls under the system bars: $problems", problems.isEmpty())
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
            turnTo(1, true)
            picture("rail-scale-$scale")
            problems += cutLabels().map { "$it at the text size $scale" }
        }
        turnTo(0, true)
        assertTrue("Labels that are cut: $problems", problems.isEmpty())
    }
}
