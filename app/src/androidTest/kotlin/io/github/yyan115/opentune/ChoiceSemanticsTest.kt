package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.playback.EqualizerInfo
import io.github.yyan115.opentune.ui.EqualizerSheet
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.labelRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A screen reader says what the person who looks at a choice sees: each option is a radio button,
 * and the option that is chosen is selected. The test reads the roles and the states that Android
 * gets from every dialog, sheet and menu where one of several options is picked.
 */
// Fixes: Selected option not announced by screen readers in dialogs and menus with a choice
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ChoiceSemanticsTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun show(screen: String, state: String) {
        val case = ScreenCatalog.cases().first { it.screen == screen && it.state == state }
        compose.setContent { OpenTuneTheme("dark") { case.content(model) } }
        compose.waitForIdle()
    }

    private fun radios(): List<SemanticsNode> = compose.onAllNodes(
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    ).fetchSemanticsNodes()

    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: ""

    /** The text of each option, with whether the screen reader gets it as selected. */
    private fun choice() = radios().map {
        text(it) to
            (it.config.getOrNull(SemanticsProperties.Selected) == true)
    }

    private fun assertChosen(expected: String, options: Int) {
        val found = choice()
        assertEquals("Options that are radio buttons: $found", options, found.size)
        assertEquals(
            "The selected options: $found",
            listOf(expected),
            found.filter { it.second }.map { it.first }
        )
    }

    @Test fun theDialogOfVolumeNormalizationSaysWhichOptionIsSelected() {
        show("NormalizationDialog", "track")
        assertChosen(context.getString(R.string.normalization_track), 3)
    }

    @Test fun theDialogOfTheDownloadQualitySaysWhichOptionIsSelected() {
        show("SettingsScreen", "signed in")
        val settings = Settings(welcomeDone = true)
        compose.onNode(
            hasText(context.getString(R.string.settings_quality_wifi)) and hasClickAction()
        )
            .performClick()
        compose.waitForIdle()
        assertChosen(context.getString(settings.quality.labelRes()), AudioQuality.entries.size)
    }

    @Test fun theDialogOfTheMobileQualitySaysWhichOptionIsSelected() {
        show("SettingsScreen", "signed in")
        val settings = Settings(welcomeDone = true)
        compose.onNode(
            hasText(context.getString(R.string.settings_quality_mobile)) and hasClickAction()
        ).performClick()
        compose.waitForIdle()
        assertChosen(
            context.getString(settings.mobileQuality.labelRes()),
            AudioQuality.entries.size
        )
    }

    @Test fun theDialogOfANewPlaylistSaysWhereItIsKept() {
        show("NewPlaylistDialog", "signed in")
        assertChosen(context.getString(R.string.playlist_home_account), 2)
    }

    @Test fun theMenuOfTheSortOrderOfFilesSaysWhichOrderIsSelected() {
        show("OnDeviceScreen", "files and playlists")
        compose.onNode(hasContentDescription("Sort by", substring = true)).performClick()
        compose.waitForIdle()
        val found = choice()
        assertTrue("The orders are radio buttons: $found", found.size >= 3)
        assertEquals("One order is selected: $found", 1, found.count { it.second })
    }

    @Test fun theMenuOfTheSortOrderOfTheLibrarySaysWhichOrderIsSelected() {
        show("LibraryScreen", "signed in")
        compose.onNode(hasContentDescription("Sort by", substring = true)).performClick()
        compose.waitForIdle()
        val found = choice()
        assertTrue("The orders are radio buttons: $found", found.size >= 3)
        assertEquals("One order is selected: $found", 1, found.count { it.second })
    }

    @Test fun theMenuOfTheEqualizerPresetsSaysWhichPresetIsSelected() {
        val info = EqualizerInfo.read(InstrumentationRegistry.getInstrumentation().targetContext) {}
        assumeTrue(
            "This device has no equalizer with presets",
            info != null && info.presets.size >= 2
        )
        compose.setContent {
            OpenTuneTheme("dark") {
                EqualizerSheet(Settings(equalizer = true, equalizerUsesCustom = true), {}, {})
            }
        }
        compose.onNode(hasText("Custom") and hasClickAction()).performClick()
        compose.waitForIdle()
        val found = choice()
        // The presets of the list, each name once, and Custom.
        val listed = info!!.choices("Flat").size + 1
        assertEquals("Presets that are radio buttons: $found", listed, found.size)
        assertEquals(
            "Custom is selected: $found",
            listOf("Custom"),
            found.filter {
                it.second
            }.map { it.first }
        )
    }

    @Test fun thePageOfAvoidRepeatsSaysWhichWindowIsSelected() {
        show("AvoidRepeatsPage", "default")
        val found = choice()
        assertTrue("The windows are radio buttons: $found", found.size >= 4)
        assertEquals("One window is selected: $found", 1, found.count { it.second })
    }
}
