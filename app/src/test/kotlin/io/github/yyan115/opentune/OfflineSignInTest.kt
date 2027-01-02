package io.github.yyan115.opentune

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.startLogin
import javax.crypto.KeyGenerator
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * The offline switch is shown only while an account is connected. A session that was lost leaves
 * it as it was, and the listener must still be able to connect TIDAL again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OfflineSignInTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val models = ViewModelStore()
    private lateinit var model: MainViewModel

    @Before fun open() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        ReflectionHelpers.setField(
            app,
            "sessions\$delegate",
            lazyOf(
                SecureSessionStore(app) {
                    key
                }
            )
        )
        // The client of the app, with its offline mode, and TIDAL behind it.
        val http = app.http.newBuilder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            val body = when {
                path.endsWith("/token") ->
                    """{"access_token":"a","refresh_token":"r","expires_in":3600}"""

                path.endsWith("/sessions") -> """{"userId":1,"countryCode":"US"}"""

                else -> """{"items":[],"totalNumberOfItems":0}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody(null)).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        model = MainViewModel(app)
        models.put("model", model)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun close() = models.clear()

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    /** The listener taps Connect TIDAL, signs in in the browser and comes back to the app. */
    private fun connect() {
        startLogin(app, model)
        val state = checkNotNull(app.sessions.pendingPkce()).state
        model.completeBrowserLogin("tidal://login/auth?code=1&state=$state")
        until("the answer of the sign-in") { !model.state.value.signingIn }
    }

    @Test fun aSignInThatIsOnlyStartedLeavesOfflineModeAsAConnectedListenerSetIt() {
        connect()
        app.settings.update { it.copy(offline = true) }
        // The row of an ended session starts a sign-in, which may never be finished.
        startLogin(app, model)
        model.cancelLogin()
        assertEquals(true, app.settings.state.value.offline)
        connect()
        assertEquals(null, model.state.value.error)
        assertEquals(true, app.settings.state.value.offline)
    }

    // Fixes: Sign-in failing when Offline mode was on while no account was connected
    @Test fun aListenerWhoseSessionWasLostInOfflineModeCanConnectAgain() {
        app.settings.update { it.copy(offline = true) }
        connect()
        assertEquals(null, model.state.value.error)
        assertEquals(true, model.state.value.signedIn)
        assertEquals(false, app.settings.state.value.offline)
    }

    // Fixes the kind (table): Sign-in failing when Offline mode was on while no account was connected
    @Test fun theSignInWorksWhateverOfflineModeSaid() {
        for (offline in listOf(true, false, true)) {
            app.settings.update { it.copy(offline = offline) }
            connect()
            assertEquals("Offline mode was $offline", true, model.state.value.signedIn)
            app.sessions.clear()
            app.tidal.signOut()
            model.signOut()
            until("signed out") { !model.state.value.signedIn }
        }
    }
}
