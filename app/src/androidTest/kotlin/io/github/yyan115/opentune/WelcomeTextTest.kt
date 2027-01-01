package io.github.yyan115.opentune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.WelcomeScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The first screen of a small phone with the largest text, in the typefaces of a phone. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class WelcomeTextTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    // Fixes: Words cut or broken on small phones and with large text
    @Test fun everyLineOfTheNoticeAboutTidalShowsInFull() {
        compose.setContent {
            val density = Density(LocalDensity.current.density, 2f)
            CompositionLocalProvider(LocalDensity provides density) {
                OpenTuneTheme("dark") {
                    Box(Modifier.requiredSize(320.dp, 568.dp)) { WelcomeScreen({}, {}) }
                }
            }
        }
        for (note in listOf(R.string.welcome_note, R.string.welcome_risk)) {
            val found = mutableListOf<TextLayoutResult>()
            val node = compose.onNodeWithText(app.getString(note), useUnmergedTree = true)
                .fetchSemanticsNode()
            val _ = node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(found)
            val layout = found.single()
            val widest = (0 until layout.lineCount).maxOf {
                layout.getLineRight(it) - layout.getLineLeft(it)
            }
            val text = layout.layoutInput.text.text
            val shown = layout.getLineEnd(layout.lineCount - 1)
            assertEquals(
                "Shown ${text.take(shown)} in ${layout.lineCount} lines, widest $widest px",
                listOf(true, true),
                listOf(shown == text.length, widest <= layout.size.width + 1)
            )
        }
    }
}
