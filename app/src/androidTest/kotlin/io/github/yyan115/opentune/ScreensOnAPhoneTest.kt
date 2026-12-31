package io.github.yyan115.opentune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** What Android measures and offers on the screen of the phone that runs the test. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ScreensOnAPhoneTest {
    private val fake = FakeTidal()
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(fake).around(screen)

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]

    @Before fun prepare() {
        screen.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, theme = "dark") }
        }
    }

    private fun there(text: String, part: Boolean = false) =
        screen.onAllNodes(hasText(text, substring = part)).fetchSemanticsNodes().isNotEmpty()

    private fun cut(start: String): Boolean {
        val results = mutableListOf<TextLayoutResult>()
        val node = screen.onNode(hasText(start, substring = true)).fetchSemanticsNode()
        screen.runOnUiThread {
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        }
        return results.single().hasVisualOverflow
    }

    // How many lines a text takes depends on the width of the screen and on its letters.
    @Test fun readMoreIsThereWhenTheTextIsCutOnThisScreen() {
        val texts = listOf(
            "Alpha.<br><br>Born later.<br><br>Plays still.",
            "Beta " + "has a text of some words. ".repeat(10),
            "Gamma " + "has a much longer text of many words. ".repeat(80),
            "Delta has one line."
        )
        val pages = texts.mapIndexed { number, bio ->
            "pages/data/$number" to """{"title":"Page","rows":[{"modules":[
                {"id":"h","type":"ARTIST_HEADER","artist":{"id":6,"name":"Artist 6"},
                "bio":{"text":"$bio","source":"TIDAL"}}]}]}"""
        }.toMap()
        fake.pages = { path, _ -> pages[path] }
        val more = app.getString(R.string.text_read_more)
        val cuts = texts.mapIndexed { number, bio ->
            screen.runOnIdle {
                model.closeAll()
                model.openPage(PageRoute.path("pages/data/$number"))
            }
            val start = bio.substringBefore(' ').substringBefore('<')
            screen.waitUntil(20_000) { there(start, part = true) }
            screen.waitForIdle()
            val cut = cut(start)
            assertEquals("Read more under $start", cut, there(more))
            cut
        }
        assertEquals("The lines of the first text", true, cuts[0])
        assertEquals("The longest text", true, cuts[2])
        assertEquals("The shortest text", false, cuts[3])
    }
}
