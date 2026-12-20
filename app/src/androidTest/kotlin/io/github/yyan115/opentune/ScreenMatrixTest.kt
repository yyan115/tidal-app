package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ScreenMatrix.Row
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertTrue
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
@org.junit.runners.Parameterized.UseParametersRunnerFactory(
    CheckedParametersRunnerFactory::class
)
class ScreenMatrixTest(private val screen: String) {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class Shown(val case: ScreenCase, val row: Row, val tick: Int)

    companion object {
        /**
         * One test for each screen of the registry, so that the report names the screen that breaks
         * a rule.
         */
        @JvmStatic
        @org.junit.runners.Parameterized.Parameters(name = "{0}")
        fun screens(): List<String> = ScreenRegistry.rendered.sorted().filter { name ->
            InstrumentationRegistry.getArguments().getString(
                "matrixScreens"
            )?.split(",")?.contains(name)
                ?: true
        }
        private val rows: List<Row> by lazy { ScreenMatrix.rows(argument("matrixStrength", 2)) }
        private fun argument(name: String, default: Int) =
            InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull() ?: default
    }

    @Test fun everyScreenInEveryStateKeepsTheRulesOnEverySetting() {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        // The three device jobs of the CI each run a third of the rows, and together they run all
        // of them. A run by hand runs every row.
        val stride = argument("matrixStride", 1)
        val offset = argument("matrixOffset", 0)
        // A message of the system that rises over the top of the screen hides a text, and the check
        // would then report a text that is fine.
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
            "settings put global heads_up_notifications_enabled 0"
        ).close()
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
        for ((caseIndex, case) in ScreenCatalog.cases().filter {
            it.screen == screen
        }.withIndex()) {
            for ((rowIndex, row) in rows.withIndex()) {
                if ((rowIndex + caseIndex) % stride != offset) continue
                val where = ScreenMatrix.where(case, row)
                renders++
                shown.value = Shown(case, row, renders)
                compose.waitForIdle()
                try {
                    val layout = LayoutRules.problems(compose, case.screen)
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
                        if (contrast.isEmpty()) Readability.problems(compose, keep = name)
                    }
                    layout.forEach { failures += "$where: $it" }
                    contrast.forEach { failures += "$where: $it" }
                } catch (error: Throwable) {
                    failures += "$where: the rules could not run: " +
                        "${error.javaClass.simpleName} ${error.message?.take(120)}"
                }
            }
        }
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
