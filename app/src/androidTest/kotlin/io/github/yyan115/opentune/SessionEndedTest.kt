package io.github.yyan115.opentune

import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * TIDAL ends a session, for example after a change of the password. Settings says so and offers a
 * sign-in, which keeps what the device holds.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SessionEndedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val tidal = FakeTidal()

    private val start = object : ExternalResource() {
        override fun before() {
            tidal.tokenError = "invalid_grant"
            tidal.refuse = "favorites/tracks" to 401
            // A listener whose session ends has answered the permissions page. A sign-in on a phone
            // that never showed it is followed by that page, and the message waits for it.
            app.settings.update {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    setupShown = true
                )
            }
        }

        override fun after() {
            app.sessions.clearPkce()
            app.library.clearCache(tidal.userId)
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(start).around(screen)
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private fun text(id: Int) = app.getString(id)

    private fun count(id: Int) = screen.onAllNodes(hasText(text(id))).fetchSemanticsNodes().size

    // Fixes: Settings showing Connected to TIDAL after TIDAL ended the session
    @Test fun settingsOffersANewSignInThatKeepsTheAccount() {
        screen.waitUntil(30_000) { tidal.log.any { "oauth/token" in it } }
        screen.waitUntil(30_000) { !model.state.value.syncing }
        screen.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
        screen.waitForIdle()
        screen.onNodeWithText(text(R.string.error_session_expired)).assertIsDisplayed()
        assertEquals(0, count(R.string.settings_connected))
        // The browser does not open in a test. Its answer comes back as TIDAL would send it.
        val browser = IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") }
        val monitor = instrumentation.addMonitor(
            browser,
            Instrumentation.ActivityResult(0, null),
            true
        )
        try {
            screen.onNode(hasText(text(R.string.login_button)) and hasClickAction())
                .performClick()
            screen.waitUntil(10_000) { app.sessions.pendingPkce() != null }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        val login = app.sessions.pendingPkce()
        assertNotNull(login)
        tidal.tokenError = null
        tidal.refuse = null
        screen.runOnIdle {
            model.completeBrowserLogin("tidal://login/auth?code=again&state=${login?.state}")
        }
        // The row of Settings says it, and so does the message of the sign-in.
        screen.waitUntil(30_000) { count(R.string.settings_connected) > 1 }
        assertEquals(0, count(R.string.error_session_expired))
    }
}
