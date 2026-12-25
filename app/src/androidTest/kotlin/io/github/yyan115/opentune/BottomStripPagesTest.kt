package io.github.yyan115.opentune

import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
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
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createEmptyComposeRule()
    private var before = ""

    @Before fun threeButtons() {
        before = BottomStrip.useThreeButtons()
        Thread.sleep(1500)
    }

    @After fun restore() {
        BottomStrip.shell("cmd uimode night auto")
        BottomStrip.restore(before)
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
            org.junit.Assume.assumeTrue(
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
    private fun everyTheme(page: String, night: String) {
        val failures = mutableListOf<String>()
        BottomStrip.shell("cmd uimode night $night")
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

    @Test fun homeHasNoBandBehindTheButtonsAtNight() = everyTheme("home", "yes")

    @Test fun homeHasNoBandBehindTheButtonsByDay() = everyTheme("home", "no")

    @Test fun thePlayerHasNoBandBehindTheButtonsAtNight() = everyTheme("player", "yes")

    @Test fun thePlayerHasNoBandBehindTheButtonsByDay() = everyTheme("player", "no")

    @Test fun theSettingsHaveNoBandBehindTheButtonsAtNight() = everyTheme("settings", "yes")

    @Test fun theSettingsHaveNoBandBehindTheButtonsByDay() = everyTheme("settings", "no")
}
