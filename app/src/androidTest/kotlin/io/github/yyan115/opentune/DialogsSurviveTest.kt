package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Android builds the screen again when the phone changes to its dark theme, and after it ended the
 * app in the background. What the listener typed and what they asked for are still there.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DialogsSurviveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val tidal = FakeTidal()

    private val start = object : ExternalResource() {
        override fun before() {
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false)
            }
        }
    }
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(start).around(compose)
        .around(ClosedKeyboard())

    private fun text(id: Int) = app.getString(id)

    private fun tap(label: String) {
        val button = hasText(label) and hasClickAction()
        // While the screen is built again there is no root, and no button.
        compose.waitUntil(30_000) {
            compose.onAllNodes(button)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onAllNodes(button).onFirst().performClick()
    }

    private fun assertStillTyped(typed: String) {
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        // A new dialog has a window of its own, which comes a moment after the screen.
        compose.waitUntilDisplayed(hasSetTextAction() and hasText(typed))
        compose.onNode(hasSetTextAction() and hasText(typed)).assertTextContains(typed)
    }

    // Fixes: Typed text and open dialogs lost when the theme changes or Android ends the app
    @Test fun theNameOfANewPlaylistStays() {
        tap(text(R.string.nav_library))
        tap(text(R.string.label_playlists))
        tap(text(R.string.playlist_new))
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_name)))
            .performTextInput("Long drives")
        assertStillTyped("Long drives")
    }

    // Fixes: Typed text and open dialogs lost when the theme changes or Android ends the app
    @Test fun theAddressOfAScrobblingServerStays() {
        val gear = text(R.string.nav_settings)
        compose.waitUntil(30_000) {
            compose.onAllNodesWithContentDescription(gear).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(gear).performClick()
        compose.onNodeWithTag("settings-list")
            .performScrollToNode(hasText(text(R.string.scrobble_title)))
        tap(text(R.string.scrobble_title))
        compose.onNode(hasSetTextAction() and hasText(text(R.string.scrobble_server)))
            .performTextReplacement("https://music.example")
        assertStillTyped("https://music.example")
    }

    // Fixes: TIDAL link lost when the screen is built again before the first sign-in ends
    @Test fun aLinkThatWaitsForTheFirstScreensOpensAfterThem() {
        compose.runOnIdle { app.settings.update { it.copy(setupPending = true) } }
        compose.waitForIdle()
        compose.runOnIdle {
            compose.activity.startActivity(
                Intent(compose.activity, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                    .setData(Uri.parse("https://tidal.com/album/1"))
            )
        }
        compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        // The button is below the permissions on a low screen.
        compose.onNodeWithTag("setup-continue").performScrollTo()
        tap(text(R.string.setup_continue))
        // The page of the link lies over the main screens, with a way back.
        val back = text(R.string.action_back)
        compose.waitUntil(20_000) {
            compose.onAllNodesWithContentDescription(back)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }
}
