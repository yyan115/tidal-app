package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ScreenMatrix.Row
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlin.time.Duration
import org.junit.Assert.assertTrue
import org.junit.AssumptionViolatedException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every screen in every state, on the settings of the phone that the covering array lists, under
 * the layout rules and the contrast rule. The settings are the theme, the size of the text, the
 * size of the screen and the direction of the text. The picture tests on the build machine run the
 * same matrix on the same catalog.
 */
@UnstableApi
@RunWith(org.junit.runners.Parameterized::class)
class ScreenMatrixTest(private val part: String) {
    @get:Rule(order = -3)
    val display = DisplaySettings()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    /**
     * Every drawing is judged at rest, so an animation goes to its end in one frame. A sheet or a
     * dialog otherwise slides in over some 40 frames, each of which waits for the screen.
     */
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        // The time limit of the runner holds each test. The one of the rule would be a minute.
        ComposeUiTestConfig(effectContext = NoAnimationTime, testTimeout = Duration.INFINITE)
    )

    private object NoAnimationTime : MotionDurationScale {
        override val scaleFactor = 0f
    }

    private class Shown(val case: ScreenCase, val row: Row, val tick: Int)

    companion object {
        /**
         * The most states of a screen that one test shows. The time of a test grows with its
         * states, so a screen with more of them has a second test, and a third. A sheet is a window
         * of its own and takes about half as long again for each state as a page, and the slower
         * build machines take up to twice the time of the faster ones. Four states keep a test of a
         * sheet inside the time that .github/time-budgets.json gives one test on both.
         */
        private const val STATES = 4

        /**
         * The states of each test by its name, which is the one of the screen, so that the report
         * names the screen that breaks a rule. A further test of a screen adds its number.
         */
        private val parts: Map<String, List<ScreenCase>> by lazy {
            val cases = ScreenCatalog.cases() + ScreenCatalog.deviceCases()
            ScreenRegistry.rendered.sorted().flatMap { screen ->
                cases.filter { it.screen == screen }.chunked(STATES).mapIndexed { index, states ->
                    (if (index == 0) screen else "$screen, part ${index + 1}") to states
                }
            }.toMap()
        }

        @JvmStatic
        @org.junit.runners.Parameterized.Parameters(name = "{0}")
        fun screens(): List<String> = parts.keys.filter { name ->
            InstrumentationRegistry.getArguments().getString(
                "matrixScreens"
            )?.split(",")?.contains(name.substringBefore(','))
                ?: true
        }
        private fun argument(name: String, default: Int) =
            InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull() ?: default
    }

    /**
     * The build machine has no bars of the system and no camera in the screen, so every window of
     * the phone is told that it has none either.
     */
    private fun withoutBars(tree: List<SemanticsNode>) {
        compose.runOnUiThread {
            for (view in tree.mapNotNull { (it.root as? ViewRootForTest)?.view }) {
                ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.CONSUMED)
            }
        }
        compose.waitForIdle()
    }

    /** Keeps the places of the elements for scripts/compare_screens.py. */
    private fun keep(places: List<String>) {
        val folder = checkNotNull(
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        ) { "The runner names no folder for the places" }
        File(folder, "places-$part.tsv").writeText(places.joinToString("\n", postfix = "\n"))
    }

    @Test fun everyScreenInEveryStateKeepsTheRulesOnEverySetting() {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        // The three device jobs of the CI each run a third of the rows, and together they run all
        // of them. A run by hand runs every row.
        val stride = argument("matrixStride", 1)
        val offset = argument("matrixOffset", 0)
        display.noPopUps()
        val measured = InstrumentationRegistry.getArguments().getString("measuredScreen")
        // A display that lies on its side shows the screens on their side as well.
        val turned = display.quarters() % 2 != 0
        val rows = ScreenMatrix.rows(argument("matrixStrength", 2), turned).filter {
            measured == null || it.size.name == measured
        }
        val places = mutableListOf<String>()
        val failures = mutableListOf<String>()
        var renders = 0
        var saved = 0
        val started = System.currentTimeMillis()
        val checksBefore = AccessibilityChecks.milliseconds
        val shown = mutableStateOf<Shown?>(null)
        compose.setContent {
            shown.value?.let { now ->
                key(now.tick) { ScreenMatrix.Frame(now.case, now.row, model) }
            }
        }
        for ((caseIndex, case) in parts.getValue(part).withIndex()) {
            for ((rowIndex, row) in rows.withIndex()) {
                if ((rowIndex + caseIndex) % stride != offset) continue
                val where = ScreenMatrix.where(case, row)
                renders++
                // The first read of the layout rules waits until the screen is at rest.
                shown.value = Shown(case, row, renders)
                try {
                    if (measured != null) withoutBars(LayoutRules.tree(compose))
                    val tree = LayoutRules.tree(compose)
                    if (measured != null) {
                        places += ScreenPlaces.title(case, row)
                        places += ScreenPlaces.of(tree, compose.density.density)
                    }
                    val layout = LayoutRules.problems(compose, case.screen, tree) +
                        NothingThere.problems(compose, case, tree)
                    val name = "matrix-${case.screen}-${case.state}-$renders".replace(' ', '-')
                    val contrast = if (rowIndex % 6 == 0) {
                        Readability.problems(compose, keepProblems = name.takeIf { saved < 12 })
                    } else {
                        emptyList()
                    }
                    // The first few screens that break a rule are kept as pictures, so that the
                    // report can be read against what was on the screen.
                    if ((layout.isNotEmpty() || contrast.isNotEmpty()) && saved < 12) {
                        saved++
                        if (contrast.isEmpty()) {
                            val _ = Readability.problems(compose, keep = name)
                        }
                    }
                    layout.forEach { failures += "$where: $it" }
                    contrast.forEach { failures += "$where: $it" }
                } catch (unseen: TheAppCannotBeSeen) {
                    // The rows after this one would say the same.
                    throw unseen
                } catch (leftOut: AssumptionViolatedException) {
                    throw leftOut
                } catch (error: Throwable) {
                    android.util.Log.e("ScreenMatrix", "$where: the rules could not run", error)
                    failures += "$where: the rules could not run: " +
                        "${error.javaClass.simpleName} ${error.message?.take(120)}"
                }
            }
        }
        if (measured != null) keep(places)
        android.util.Log.i(
            "ScreenMatrix",
            "$renders renders in ${(System.currentTimeMillis() - started) / 1000} s, " +
                "${(AccessibilityChecks.milliseconds - checksBefore) / 1000} s of them for " +
                "the accessibility checks, " +
                "${failures.size} problems"
        )
        failures.distinct().forEach { android.util.Log.w("ScreenMatrix", it) }
        assertTrue(ScreenMatrix.report(renders, failures), failures.isEmpty())
    }
}
