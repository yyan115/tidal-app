package io.github.yyan115.opentune

import android.app.Activity
import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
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
    }

    /**
     * The height of the bar of the buttons, once it shows and the page has the night or day of the
     * phone. A phone with keys of its own has no such bar, so the test is skipped there.
     */
    private fun heightOfTheBar(scenario: ActivityScenario<Activity>, night: Boolean): Int {
        assumeTrue("This device has no navigation bar", SystemBarWindows.keysOnTheScreen)
        var height = 0
        var shows = false
        val follows = PreviewThemes.waitFor(scenario, BAR_LIMIT_MS) { activity ->
            height = PreviewThemes.barHeight(activity)
            shows = PreviewThemes.hasBar(activity)
            val mode = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            shows && (mode == Configuration.UI_MODE_NIGHT_YES) == night
        }
        assertTrue("The bar of three buttons did not come, its inset is $height px", shows)
        assertTrue("The page does not follow the phone to night=$night", follows)
        return height
    }

    /** Whether the page shows a text. A page that shows nothing has the colour of its strip too. */
    private fun showsText() = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
        useUnmergedTree = true
    ).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    /**
     * A page in every theme, with the phone at night or by day. Each has its own test, so that the
     * parts of the checks share them.
     */
    private fun everyTheme(page: String, night: Boolean) {
        val failures = mutableListOf<String>()
        display.night(night)
        var height = 0
        PreviewThemes.forEach(
            compose,
            page,
            ready = { height = heightOfTheBar(it, night) }
        ) { theme, picture ->
            val problem = if (showsText()) {
                BottomStrip.problem(picture, height)
            } else {
                "the page shows no text"
            }
            problem?.let { failures += "$page in $theme with the phone at night=$night: $it" }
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

    private companion object {
        /** The time in which the bar of a phone with keys on the screen shows. */
        const val BAR_LIMIT_MS = 15_000L
    }
}
