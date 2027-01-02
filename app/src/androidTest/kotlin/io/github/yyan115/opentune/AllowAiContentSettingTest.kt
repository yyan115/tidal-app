package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Settings list of a listener with an account has the switch "Allow AI content" in the TIDAL
 * section. It is on until the listener turns it off.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AllowAiContentSettingTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp

    @After fun restore() {
        app.settings.update { it.copy(allowAiContent = true) }
    }

    private fun show(signedIn: Boolean, settings: Settings = Settings(welcomeDone = true)) {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.setContent {
            OpenTuneTheme("dark") {
                SettingsScreen(AppState(signedIn = signedIn, settings = settings), model, {}, {})
            }
        }
    }

    @Test fun aNewInstallAllowsAiContent() {
        assertTrue(Settings().allowAiContent)
    }

    @Test fun theSwitchSitsInTheTidalSectionAndHasNoDescription() {
        show(signedIn = true)
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Allow AI content"))
        val row = compose.onNode(hasText("Allow AI content") and hasClickAction())
        row.assertIsDisplayed().assertIsOn()
        assertEquals(
            "The row holds its name and nothing else",
            listOf("Allow AI content"),
            row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.map { it.text }
        )
        // The switch is part of the TIDAL section, so it comes after the section title and before
        // the Appearance section.
        val tidal = compose.onNodeWithText("TIDAL").fetchSemanticsNode().boundsInRoot.top
        val top = row.fetchSemanticsNode().boundsInRoot.top
        val appearance = compose.onAllNodesWithText(
            "Appearance"
        ).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        assertTrue("The row is below the TIDAL title", top > tidal)
        if (appearance != null) assertTrue("The row is above Appearance", top < appearance)
    }

    @Test fun aTapTurnsTheSettingOff() {
        show(signedIn = true)
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Allow AI content"))
        compose.onNode(hasText("Allow AI content") and hasClickAction()).performClick()
        compose.waitUntilWhileThePhoneRuns(5_000) { !app.settings.state.value.allowAiContent }
        assertFalse(app.settings.state.value.allowAiContent)
    }

    @Test fun theSwitchShowsTheChoiceOfTheListener() {
        show(signedIn = true, settings = Settings(welcomeDone = true, allowAiContent = false))
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Allow AI content"))
        compose.onNode(hasText("Allow AI content") and hasClickAction()).assertIsOff()
    }

    @Test fun signedOutListenersDoNotSeeTheSwitch() {
        show(signedIn = false)
        compose.onAllNodesWithText("Allow AI content").assertCountEquals(0)
    }
}
