package io.github.yyan115.opentune.pictures

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.yyan115.opentune.AccessibilityChecks
import io.github.yyan115.opentune.LayoutRules
import io.github.yyan115.opentune.Readability
import io.github.yyan115.opentune.ScreenCase
import io.github.yyan115.opentune.ScreenCatalog
import io.github.yyan115.opentune.ScreenMatrix
import io.github.yyan115.opentune.ScreenMatrix.Row
import io.github.yyan115.opentune.ScreenRegistry
import io.github.yyan115.opentune.problemsPerWindow
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * Every screen of the catalog in every state, on the rows of the matrix that have one size of
 * screen, held to the layout rules and the contrast rule of the device tests, with a picture of
 * each render. The window has the size of the screen, so a sheet or a dialog is as large as it is
 * on that phone. The subclasses set the size and take a part of the screens each.
 *
 * The pictures go to the folder that the build names in picture.output. They are no part of the
 * repository: the job of the check uploads them.
 */
@OptIn(ExperimentalRoborazziApi::class)
@UnstableApi
abstract class ScreenPicturesTest(private val screen: String, private val size: String) {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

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
         * screens are dealt out in turn in the order of their names.
         */
        fun screensOf(part: Int): List<Array<Any>> =
            (ScreenRegistry.rendered - PictureGaps.screens.keys).sorted()
                .filterIndexed { index, _ -> index % PARTS == part }.map { arrayOf(it) }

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
            listOf(slug(case.state), row.theme, "text-${row.scale}x", row.size.name, direction)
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
    }

    /** Draws the screen and breaks the rules down into the problems of this render. */
    private fun problemsOf(case: ScreenCase, file: File): List<String> {
        val layout = LayoutRules.problems(compose, case.screen) + blank()
        file.parentFile!!.mkdirs()
        captureScreenRoboImage(file)
        return layout + Readability.problemsPerWindow(compose)
    }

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
        val rows = ScreenMatrix.rows().filter { it.size.name == size }
        for (case in ScreenCatalog.cases().filter { it.screen == screen }) {
            for (row in rows) {
                show(shown, Shown(case, row, ++renders))
                val where = ScreenMatrix.where(case, row)
                try {
                    problemsOf(case, fileOf(case, row)).forEach { failures += "$where: $it" }
                } catch (error: Throwable) {
                    failures += "$where: the rules could not run: " +
                        "${error.javaClass.simpleName} ${error.message?.take(120)} at " +
                        error.stackTrace.take(6).joinToString(" < ") {
                            "${it.className.substringAfterLast('.')}.${it.methodName}"
                        }
                }
            }
        }
        println("$screen: $renders pictures, ${AccessibilityChecks.milliseconds} ms of checks")
        assertTrue(ScreenMatrix.report(renders, failures), failures.isEmpty())
    }
}
