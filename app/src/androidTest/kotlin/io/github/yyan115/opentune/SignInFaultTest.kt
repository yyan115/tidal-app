package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** A sign-in that TIDAL refuses after the browser answered is written with the answer of TIDAL. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SignInFaultTest {
    private val fake = FakeTidal(signedIn = false)
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(fake).around(screen)
    private val app get() = screen.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]

    @After fun clean() {
        app.sessions.clearPkce()
        fake.tokenError = null
    }

    @Test fun aSignInThatTidalRefusesIsWritten() {
        screen.runOnIdle { model.settings { it.copy(offline = false, welcomeDone = true) } }
        val since = System.currentTimeMillis()
        fake.tokenError = "invalid_grant"
        val login = screen.runOnIdle { model.beginBrowserLogin() }
        screen.runOnIdle {
            model.completeBrowserLogin("tidal://login/auth?code=refused&state=${login.state}")
        }
        val line = detailOf(Fault.SIGN_IN_FAILED, app.faultLine(Fault.SIGN_IN_FAILED, since))
        assertTrue(
            "The line keeps the answer of TIDAL: $line",
            line.contains("HTTP 401") &&
                line.contains("TIDAL refused the sign-in with invalid_grant")
        )
        assertFalse(model.state.value.signedIn)
    }
}
