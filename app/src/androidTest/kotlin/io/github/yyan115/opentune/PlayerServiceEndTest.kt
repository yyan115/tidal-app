package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player service ends without leaving anything of itself in the app, which lives on. The
 * policy of the audio output is a field of the app, so it must not hold the service by a callback.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerServiceEndTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp

    private fun await(what: String, seconds: Long = 15, met: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!met()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(100)
        }
    }

    // Fixes: Player service staying in memory after it stops
    @Test fun theOutputPolicyHoldsNoCallbackOfTheServiceOnceItHasStopped() {
        val begin = System.currentTimeMillis()
        val controller = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
        try {
            assertNotNull(
                "The running service reacts to a blocked output",
                OutputPolicy.state.onBlocked
            )
        } finally {
            instrumentation.runOnMainSync(controller::release)
        }
        context.stopService(Intent(context, PlaybackService::class.java))
        await("the service ends") {
            app.debugLog.entries().any { it.at >= begin && it.text == "playback service stopped" }
        }
        await("the service has let go of the policy") { OutputPolicy.state.onBlocked == null }
        assertNull(OutputPolicy.state.onBlocked)
    }
}
