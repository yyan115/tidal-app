package io.github.yyan115.opentune

import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * With the three-button navigation, the strip behind the buttons has the colour of the page above
 * it, on every page and in every theme.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BottomStripPagesTest {
    @get:Rule(order = -3)
    val display = DisplaySettings()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createEmptyComposeRule()

    @Before fun threeButtons() {
        DisplaySettings.noButtons.let { assumeTrue(it, it == null) }
        display.show(DisplaySettings.Edge.BUTTONS)
        Thread.sleep(1500)
    }

    private fun problemOf(page: String, theme: String): String? {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var height = 0
        ActivityScenario.launch<android.app.Activity>(
            Intent().setClassName(
                context.packageName,
                "io.github.yyan115.opentune.preview.ThemePreviewActivity"
            )
                .putExtra("page", page).putExtra("theme", theme)
        ).use { scenario ->
            compose.waitForIdle()
            Thread.sleep(1200)
            compose.waitForIdle()
            scenario.onActivity { activity ->
                height = ViewCompat.getRootWindowInsets(
                    activity.window.decorView
                )?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom
                    ?: 0
            }
            val density = context.resources.displayMetrics.density
            // The three buttons need a bar of 48 dp. A smaller inset means that the phone shows no
            // such bar and the test would prove nothing.
            assumeTrue(
                "The phone shows no bar of three buttons, because its inset is ${height / density} dp, so there is no strip to check",
                height >= 40 * density
            )
            val bitmap = DisplayPicture.ofTheApp()
            return try {
                BottomStrip.problem(bitmap, height)
            } finally {
                bitmap.recycle()
            }
        }
    }

    /**
     * A page in every theme, with the phone at night or by day. Each has its own test, so that the
     * parts of the checks share them.
     */
    private fun everyTheme(page: String, night: Boolean) {
        val failures = mutableListOf<String>()
        display.night(night)
        Thread.sleep(1500)
        for (theme in io.github.yyan115.opentune.ui.appThemes.map { it.id }) {
            problemOf(page, theme)?.let {
                failures += "$page in $theme with the phone at night=$night: $it"
            }
        }
        assertTrue(
            "A band shows behind the buttons:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    @Test fun homeHasNoBandBehindTheButtonsAtNight() = everyTheme("home", night = true)

    @Test fun homeHasNoBandBehindTheButtonsByDay() = everyTheme("home", night = false)

    @Test fun thePlayerHasNoBandBehindTheButtonsAtNight() = everyTheme("player", night = true)

    @Test fun thePlayerHasNoBandBehindTheButtonsByDay() = everyTheme("player", night = false)

    @Test fun theSettingsHaveNoBandBehindTheButtonsAtNight() = everyTheme("settings", night = true)

    @Test fun theSettingsHaveNoBandBehindTheButtonsByDay() = everyTheme("settings", night = false)
}
