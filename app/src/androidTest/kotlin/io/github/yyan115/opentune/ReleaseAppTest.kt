package io.github.yyan115.opentune

import android.os.Build
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a listener does with the app, on the app that is released: made small by R8, without the
 * parts for the tests, and unchanged apart from the key that signs it. A class that R8 takes out
 * or renames although something asks for it by its name fails here and in no other test, because
 * they all run on the debug app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ReleaseAppTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val release = ReleaseApp()

    private val app get() = release.app

    @Test fun theFirstStartLeadsThroughTheSignInToHome() {
        app.open()
        app.press("Sign in to TIDAL")
        if (Build.VERSION.SDK_INT >= 33) {
            app.press("Allow")
            val _ = app.waitFor(Regex("Allow .* to send you notifications[?]"))
            app.press("Allow")
            val _ = app.waitFor("Allowed")
        }
        app.press("Continue")
        val _ = app.waitFor("The Hits")
        app.waitUntil("The app asks for the covers") { release.network.covers.get() > 0 }
        app.tab("Library")
        val _ = app.waitFor("2 tracks")
        val _ = app.waitFor("Song 2")
    }

    @Test fun afterTheSignOutTheAppIsNotConnectedAnyMore() {
        release.signIn()
        app.press("Settings")
        app.press("Connected to TIDAL")
        app.press("Disconnect")
        val _ = app.waitFor("Connect TIDAL")
        app.shell("am force-stop ${app.name}")
        app.open()
        app.press("Settings")
        val _ = app.waitFor("Connect TIDAL")
        assertNull(app.find("Connected to TIDAL"))
    }
}
