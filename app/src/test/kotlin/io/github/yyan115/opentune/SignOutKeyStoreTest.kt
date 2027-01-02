package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.SignOutNote
import java.security.ProviderException
import javax.crypto.KeyGenerator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/** A sign-out that the end of the app cut off is finished while the key store does not answer. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SignOutKeyStoreTest {
    private var app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val base: Context = app.baseContext
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private var busy = false

    private fun keyStore(of: OpenTuneApp) = ReflectionHelpers.setField(
        of,
        "sessions\$delegate",
        lazyOf(SecureSessionStore(of) { if (busy) throw ProviderException("busy") else key })
    )

    @Before fun aListenerWhoIsSignedIn() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        keyStore(app)
        app.sessions.write(
            Session("access", "refresh", System.currentTimeMillis() + 3_600_000, "1", "US")
        )
    }

    @Test fun theSessionEndsAlsoWhenItCannotBeReadWhileTheSignOutIsFinished() {
        assertTrue(app.tidal.signedIn)
        SignOutNote(app).write("1")
        busy = true
        app = startedAgain(app, base, prepare = ::keyStore)
        busy = false
        app = startedAgain(app, base, prepare = ::keyStore)
        assertFalse("The listener who signed out is signed in again", app.tidal.signedIn)
    }
}
