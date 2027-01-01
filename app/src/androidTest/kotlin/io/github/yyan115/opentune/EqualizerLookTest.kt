package io.github.yyan115.opentune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.EqualizerSheet
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The equalizer as a screen reader and the list of its presets show it. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class EqualizerLookTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun open() {
        compose.setContent {
            OpenTuneTheme("dark") { EqualizerSheet(Settings(equalizer = true), {}, {}) }
        }
        compose.waitForIdle()
    }

    private val sliders = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)

    // Fixes: Sliders without a name for a screen reader
    @Test fun aBandIsNamedByItsFrequency() {
        open()
        val names = compose.onAllNodes(sliders, true).fetchSemanticsNodes().map {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
        }
        assertTrue("The phone has an equalizer: $names", names.size > 1)
        assertEquals("Every band has a name: $names", names.size, names.toSet().size)
        assertTrue(names.toString(), names.all { it.endsWith("Hz") })
    }

    // Fixes: Flat twice in the equalizer list
    @Test fun theListOfPresetsNamesFlatOnce() {
        open()
        compose.onNode(hasText(app.getString(R.string.eq_preset)) and hasClickAction())
            .performScrollTo().performClick()
        compose.waitForIdle()
        val flat = hasText(app.getString(R.string.eq_flat)) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
        assertEquals(1, compose.onAllNodes(flat).fetchSemanticsNodes().size)
    }
}
