package io.github.yyan115.opentune

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bit-perfect output and the settings that change the audio are never on together, and the screen
 * says what the audio path does.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BitPerfectSettingsTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val settings get() = app.settings.state.value
    private lateinit var kept: Settings

    @Before fun keep() {
        kept = settings
    }

    @After fun restore() {
        app.settings.update { kept }
    }

    private fun show(equalizer: Boolean, normalization: String) {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        app.settings.update {
            it.copy(
                welcomeDone = true,
                bitPerfect = false,
                equalizer = equalizer,
                normalization = normalization
            )
        }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.setContent {
            OpenTuneTheme("dark") {
                val state by model.state.collectAsState()
                SettingsScreen(state.copy(signedIn = true), model, {}, {})
            }
        }
    }

    private fun tap(text: String) {
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performClick()
    }

    private fun says(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    /** The parts of the text [text] on the screen that are drawn heavier than the rest. */
    private fun heavy(text: String): List<String> {
        val layouts = mutableListOf<TextLayoutResult>()
        val _ = compose.onNodeWithText(
            text
        ).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val shown = layouts.first().layoutInput.text
        return shown.spanStyles.filter {
            it.item.fontWeight == FontWeight.SemiBold
        }.map { shown.text.substring(it.start, it.end) }
    }

    @Test fun turningItOnAsksAndTurnsTheOthersOff() {
        show(equalizer = true, normalization = "track")
        tap("Bit-perfect USB output")
        says("Turn on bit-perfect output?")
        says(
            "Equalizer and volume normalization are not compatible with it and will be turned off."
        )
        assertEquals(
            listOf("Equalizer", "volume normalization"),
            heavy(
                "Equalizer and volume normalization are not compatible with it and will be turned off."
            )
        )
        compose.onNodeWithText("Turn on").performClick()
        compose.waitUntil(5_000) { settings.bitPerfect }
        assertEquals(false, settings.equalizer)
        assertEquals("off", settings.normalization)
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Equalizer"))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(
                "Not compatible with bit-perfect output"
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun cancellingLeavesEverythingAsItWas() {
        show(equalizer = false, normalization = "album")
        tap("Bit-perfect USB output")
        says("Volume normalization is not compatible with it and will be turned off.")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(false, settings.bitPerfect)
        assertEquals("album", settings.normalization)
    }

    @Test fun aSettingThatIsNotCompatibleOffersToTurnBitPerfectOff() {
        show(equalizer = false, normalization = "off")
        tap("Bit-perfect USB output")
        compose.waitUntil(5_000) { settings.bitPerfect }
        tap("Equalizer")
        says("Turn off bit-perfect output?")
        says("Equalizer is not compatible with it.")
        assertEquals(listOf("Equalizer"), heavy("Equalizer is not compatible with it."))
        compose.onNodeWithText("Turn off").performClick()
        compose.waitUntil(5_000) { !settings.bitPerfect }
    }
}
