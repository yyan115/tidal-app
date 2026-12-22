package io.github.yyan115.opentune

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.centerX
import androidx.compose.ui.test.centerY
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.appThemes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The theme picker pages through every theme, shows each one as a preview of the real interface,
 * and applies the chosen one to the app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AppearancePageTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun screenshot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(250, 5_000)
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (
            output?.let(::File)
                ?: File(compose.activity.getExternalFilesDir(null), "screenshots")
            ).apply { mkdirs() }
        val bitmap = DisplayPicture.asItIs() ?: return
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun everyThemeCanBePreviewedAndApplied() {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.runOnIdle {
            model.settings { it.copy(theme = appThemes.first().id, welcomeDone = true) }
        }
        compose.onNodeWithContentDescription(
            compose.activity.getString(R.string.nav_settings)
        ).performClick()
        compose.onNodeWithTag(
            "settings-list"
        ).performScrollToNode(hasText(compose.activity.getString(R.string.settings_theme)))
        compose.onNodeWithText(compose.activity.getString(R.string.settings_theme)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("theme-pager").fetchSemanticsNodes().isNotEmpty()
        }
        screenshot("appearance-system")
        // The pager opens on the current theme, the first of the list, Light. The system choice
        // comes before it and the rest follow the list.
        val names = appThemes.map { compose.activity.getString(it.nameRes) }
        compose.onAllNodesWithText(names[0]).onFirst().assertExists()
        for (index in 1..appThemes.lastIndex) {
            // A preview has a fixed width, so the swipe has a fixed length. Half the width of a
            // tablet would pass more than one preview.
            val length = with(compose.density) { 120.dp.toPx() }
            compose.onNodeWithTag("theme-pager").performTouchInput {
                swipe(
                    Offset(centerX + length / 2, centerY),
                    Offset(centerX - length / 2, centerY),
                    250
                )
            }
            compose.waitForIdle()
            compose.onAllNodesWithText(names[index]).onFirst().assertExists()
            if (appThemes[index].id in setOf("cyberpunk", "paper", "gold")) {
                screenshot("appearance-${appThemes[index].id}")
            }
        }
        val before = model.state.value.settings.theme
        compose.onNodeWithTag("theme-apply").performClick()
        compose.waitUntil(5_000) { model.state.value.settings.theme != before }
        assertEquals(appThemes.last().id, model.state.value.settings.theme)
        assertNotEquals(before, model.state.value.settings.theme)
        compose.onNodeWithTag("theme-apply").assertIsNotEnabled()
        screenshot("appearance-applied")
    }
}
