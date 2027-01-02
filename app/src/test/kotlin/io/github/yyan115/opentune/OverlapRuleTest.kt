package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The rule for overlapping texts holds a tag against the words where they are drawn. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class OverlapRuleTest {
    @get:Rule(order = -1)
    val checks = ChecksOnTheBuildMachine()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A title aligned to the right, as narrow as its words, and a tag at [at]. */
    private fun overlaps(at: Alignment): List<String> {
        compose.setContent {
            OpenTuneTheme("dark") {
                Box(Modifier.width(320.dp)) {
                    Text("Album number 4", textAlign = TextAlign.Right)
                    Text("AI", Modifier.align(at).testTag("ai-tag"))
                }
            }
        }
        return LayoutRules.problems(compose).filter { it.startsWith("overlap") }
    }

    @Test fun aTagBesideTheWordsCoversNothing() {
        assertEquals(emptyList<String>(), overlaps(Alignment.TopEnd))
    }

    @Test fun aTagOnTheWordsIsFound() {
        assertEquals(1, overlaps(Alignment.TopStart).size)
    }
}
