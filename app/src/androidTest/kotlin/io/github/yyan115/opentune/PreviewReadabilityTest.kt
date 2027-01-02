package io.github.yyan115.opentune

import android.app.Activity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every text of the screens that the preview shows with sample data can be read, in every theme.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PreviewReadabilityTest {
    @get:Rule(order = -3)
    val display = DisplaySettings()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createEmptyComposeRule()

    /** Whether the page shows a text. A page that shows none has no text that is hard to read. */
    private fun showsText() = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
        useUnmergedTree = true
    ).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    private fun check(
        page: String,
        lyrics: Boolean = false,
        ready: (ActivityScenario<Activity>) -> Unit = {}
    ) {
        val name = "The $page page${if (lyrics) " with lyrics" else ""}"
        PreviewThemes.forEach(compose, page, lyrics, ready) { theme, picture ->
            assertTrue("$name shows no text in $theme", showsText())
            val problems = Readability.problems(compose, shown = picture)
            assertTrue(
                "$name is hard to read in $theme:\n" + problems.joinToString("\n"),
                problems.isEmpty()
            )
        }
    }

    @Test fun home() = check("home")

    @Test fun search() = check("search")

    @Test fun library() = check("library")

    @Test fun album() = check("album")

    @Test fun device() = check("device")

    @Test fun settings() = check("settings")

    @Test fun appearance() = check("appearance")

    /**
     * A phone with three buttons gives the app less room, and the sample screens of the theme page
     * must still show their texts in full. A large screen has room for them in either way.
     */
    @Test fun appearanceOnAPhoneWithThreeButtons() {
        DisplaySettings.noButtons.let { assumeTrue(it, it == null) }
        display.show(DisplaySettings.Edge.BUTTONS)
        // A phone where the bar never shows waits for it once and then reads the page as it is.
        var waits = true
        check("appearance") {
            if (waits) waits = PreviewThemes.waitFor(it, holds = PreviewThemes::hasBar)
        }
    }

    @Test fun player() = check("player")

    @Test fun playerWithLyrics() = check("player", lyrics = true)
}
