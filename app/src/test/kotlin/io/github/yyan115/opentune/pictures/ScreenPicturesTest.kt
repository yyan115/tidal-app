package io.github.yyan115.opentune.pictures

import android.app.Application
import android.content.res.Resources
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.yyan115.opentune.AccessibilityChecks
import io.github.yyan115.opentune.ChecksOnTheBuildMachine
import io.github.yyan115.opentune.LayoutRules
import io.github.yyan115.opentune.NothingThere
import io.github.yyan115.opentune.Readability
import io.github.yyan115.opentune.ScreenCase
import io.github.yyan115.opentune.ScreenCatalog
import io.github.yyan115.opentune.ScreenMatrix
import io.github.yyan115.opentune.ScreenMatrix.Row
import io.github.yyan115.opentune.ScreenPlaces
import io.github.yyan115.opentune.ScreenRegistry
import io.github.yyan115.opentune.problemsPerWindow
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * Every screen of the catalog in every state, on the rows of the matrix that have one size of
 * screen, held to the layout rules, the accessibility checks and the contrast rule of the device
 * tests, with a picture of each render. The window has the size of the screen, so a sheet or a
 * dialog is as large as it is on that phone. The subclasses set the size and take a part of the
 * screens each.
 *
 * A picture is the same in every run. The screens get their data from the catalog, the time zone
 * and the language are fixed, and the work of the app in the background waits while a picture is
 * drawn. Each state is drawn a second time after that work, and a picture that it changes fails.
 *
 * The pictures go to the folder that the build names in picture.output. They are no part of the
 * repository: the job of the check uploads them.
 */
@OptIn(ExperimentalRoborazziApi::class)
@UnstableApi
abstract class ScreenPicturesTest(private val screen: String, private val size: String) {
    @get:Rule(order = -1)
    val checks = ChecksOnTheBuildMachine()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val zone = TimeZone.getDefault()
    private val language = Locale.getDefault()

    /** A date or a number on a screen does not depend on the settings of the machine. */
    @Before fun fixTheTimeZoneAndTheLanguage() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Locale.setDefault(Locale.US)
    }

    @After fun restoreTheTimeZoneAndTheLanguage() {
        TimeZone.setDefault(zone)
        Locale.setDefault(language)
    }

    private val background = BackgroundWork(compose::waitForIdle)

    /** The next test of this process needs the threads, also after a test that failed. */
    @After fun letTheWorkInTheBackgroundEnd() = background.finish()

    private val judged = System.getProperty("picture.rules") != "off"

    private class Shown(val case: ScreenCase, val row: Row, val tick: Int)

    companion object {
        /**
         * The classes that share the screens of one size. The build runs test classes side by
         * side and the tests of one class one after the other, so one class for a size would use
         * one processor of the machine.
         */
        const val PARTS = 3

        /**
         * The screens of one part, one test for each, so that the report names the screen. The
         * screens with the most states are dealt out first, each to the part that has the fewest
         * states, so that the parts take about the same time.
         */
        fun screensOf(part: Int): List<Array<Any>> {
            // A run that draws some screens a second time names them, and a run that looks for a
            // screen that depends on the ones before it gives them another order.
            val named = System.getProperty("picture.screens")?.split(",")
            val order = System.getProperty("picture.order")?.let { Random(it.toLong()) }
            val states = ScreenCatalog.cases().groupingBy { it.screen }.eachCount()
            val parts = List(PARTS) { mutableListOf<String>() }
            val screens = (ScreenRegistry.rendered - PictureGaps.screens.keys).sorted()
                .filter { named == null || it in named }
            (order?.let { screens.shuffled(it) } ?: screens)
                .sortedByDescending { states.getValue(it) }
                .forEach { screen ->
                    parts.minBy { taken -> taken.sumOf { states.getValue(it) } } += screen
                }
            return (order?.let { parts[part].shuffled(it) } ?: parts[part]).map { arrayOf(it) }
        }

        private fun slug(text: String) =
            text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    }

    private fun fileOf(case: ScreenCase, row: Row): File {
        val direction = if (row.direction == androidx.compose.ui.unit.LayoutDirection.Rtl) {
            "rtl"
        } else {
            "ltr"
        }
        val name =
            listOf(
                slug(case.state),
                row.theme,
                "text-${row.scale}x",
                slug(row.size.name),
                direction
            )
        return File(
            File(System.getProperty("picture.output")!!, case.screen),
            name.joinToString("--") + ".png"
        )
    }

    /**
     * The screens do not play. The view model asks for the playback service, which Robolectric does
     * not run, and the app takes a service that refuses the connection as a player that is not
     * reachable.
     */
    private fun withoutPlaybackService() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(application).declareActionUnbindable(it) }
    }

    /** A screen that shows nothing breaks no rule, so an empty screen is a problem of its own. */
    private fun blank(): List<String> {
        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
        return if (roots.all {
                it.children.isEmpty()
            }
        ) {
            listOf("nothing is on the screen")
        } else {
            emptyList()
        }
    }

    /**
     * Changes the screen and waits for it to come to rest. The window of the screen before is
     * taken down first, so that a sheet or a dialog never opens while another one closes.
     */
    private fun show(shown: MutableState<Shown?>, next: Shown) {
        shown.value = null
        compose.waitForIdle()
        shown.value = next
        compose.waitForIdle()
        narrowTheDialogs()
    }

    /**
     * Android gives a dialog a width of its own, which is 320 dp on a phone. The window of
     * Robolectric takes the width of the screen when the dialog has enough to show, so the lines
     * of the dialog would break in other places than on a phone.
     */
    private fun narrowTheDialogs() {
        val resources = Resources.getSystem()
        val name = resources.getIdentifier("config_prefDialogWidth", "dimen", "android")
        val widest = compose.activity.resources.getDimensionPixelSize(name)
        val dialogs = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
            .mapNotNull { (it.root as? ViewRootForTest)?.view?.parent as? DialogWindowProvider }
        compose.runOnUiThread {
            dialogs.map { it.window }.filter {
                it.attributes.width == WindowManager.LayoutParams.WRAP_CONTENT &&
                    it.decorView.width > widest
            }.forEach { it.setLayout(widest, WindowManager.LayoutParams.WRAP_CONTENT) }
        }
        compose.waitForIdle()
    }

    /**
     * Breaks the rules down into the problems of this render. A run whose pictures are only
     * compared, such as the one of the base, is not held to the rules. So the pictures are drawn
     * before this: the accessibility checks have the screen laid out again, and what is below the
     * title of the player is a pixel higher then.
     */
    private fun problemsOf(case: ScreenCase): List<String> =
        LayoutRules.problems(compose, case.screen) + blank() +
            NothingThere.problems(compose, case) + Readability.problemsPerWindow(compose)

    @Test fun everyScreenInEveryStateKeepsTheRulesAndIsDrawn() {
        withoutPlaybackService()
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val shown = mutableStateOf<Shown?>(null)
        compose.setContent {
            shown.value?.let { now ->
                key(now.tick) { ScreenMatrix.Frame(now.case, now.row, model) }
            }
        }
        val failures = mutableListOf<String>()
        var renders = 0
        val turned = ScreenMatrix.turnedSizes.any { it.name == size }
        val rows = ScreenMatrix.rows(turned = turned).filter { it.size.name == size }
        // The row with the smallest text shows the most of a screen.
        val fullest = rows.minBy { it.scale }
        val places = mutableListOf<String>()
        background.hold()
        for (case in ScreenCatalog.cases().filter { it.screen == screen }) {
            for (row in rows) {
                show(shown, Shown(case, row, ++renders))
                val where = ScreenMatrix.where(case, row)
                try {
                    val file = fileOf(case, row)
                    file.parentFile!!.mkdirs()
                    captureScreenRoboImage(file)
                    places += ScreenPlaces.title(case, row)
                    places += ScreenPlaces.of(
                        LayoutRules.tree(compose),
                        compose.density.density
                    )
                    if (judged && row === fullest) {
                        background.change(file)?.let { failures += "$where: $it" }
                        background.hold()
                    }
                    if (judged) problemsOf(case).forEach { failures += "$where: $it" }
                } catch (error: Throwable) {
                    failures += "$where: the rules could not run: " +
                        "${error.javaClass.simpleName} ${error.message?.take(120)} at " +
                        error.stackTrace.take(6).joinToString(" < ") {
                            "${it.className.substringAfterLast('.')}.${it.methodName}"
                        }
                }
            }
        }
        File(System.getProperty("picture.output")!!, "places").apply { mkdirs() }
            .resolve(
                "${slug(size)}-$screen.tsv"
            ).writeText(places.joinToString("\n", postfix = "\n"))
        println("$screen: $renders pictures, ${AccessibilityChecks.milliseconds} ms of checks")
        assertTrue(ScreenMatrix.report(renders, failures), failures.isEmpty())
    }
}
