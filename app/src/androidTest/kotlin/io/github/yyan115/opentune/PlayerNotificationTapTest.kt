package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A tap on the player notification, on the lock screen or on the media controls of Android opens the full player while a song is loaded, playing
 * or paused. With nothing loaded the app opens where it was.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerNotificationTapTest {
    @get:Rule(order = -3) val emptyPlayer = EmptyPlayer()
    @get:Rule(order = -2) val cleanup = LibraryCleanup()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun song(): Track {
        val file = File(app.filesDir, "notification-tap.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input -> file.outputStream().use(input::copyTo) }
        return Track("local:notification-tap", "Notification Tap", "Tap test", localUri = Uri.fromFile(file).toString(), durationMs = 30_000).also(app.library::save)
    }

    /** Whether the full player is open: its title stands on the screen. The player stays composed below the screen while it is closed. */
    private fun playerShown() = runCatching { compose.onNode(hasTestTag("player-title"), useUnmergedTree = true).assertIsDisplayed() }.isSuccess

    /** Sends the intent that the media session gives to the notification and the other media controls of Android. */
    private fun tapTheSession() {
        val controller = MediaController.Builder(instrumentation.targetContext, SessionToken(instrumentation.targetContext,
            ComponentName(instrumentation.targetContext, PlaybackService::class.java))).buildAsync().get(20, java.util.concurrent.TimeUnit.SECONDS)
        var intent: android.app.PendingIntent? = null
        instrumentation.runOnMainSync { intent = controller.sessionActivity; controller.release() }
        assertTrue("The session has an activity to open", intent != null)
        intent!!.send()
    }

    @Test fun aTapWhileASongPlaysOpensTheFullPlayer() {
        val track = song()
        compose.runOnIdle { model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }; model.play(listOf(track)) }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        assertTrue("The full player is closed before the tap", !playerShown())
        tapTheSession()
        compose.waitUntil(10_000) { playerShown() }
    }

    @Test fun aTapWhileTheSongIsPausedOpensTheFullPlayerToo() {
        val track = song()
        compose.runOnIdle { model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }; model.play(listOf(track)) }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(10_000) { !model.state.value.playback.playing }
        tapTheSession()
        compose.waitUntil(10_000) { playerShown() }
    }

    @Test fun withNothingLoadedTheAppOpensWhereItWasAndASongStartedLaterDoesNotOpenThePlayer() {
        val track = song()
        compose.runOnIdle { model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }; model.stopPlayback() }
        compose.waitUntil(10_000) { model.state.value.playback.track == null }
        compose.mainClock.autoAdvance = false
        compose.activity.startActivity(Intent(compose.activity, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .putExtra(MainActivity.EXTRA_PLAYER, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrumentation.waitForIdleSync()
        // The request waits a moment for the queue of the player, and then ends.
        compose.mainClock.advanceTimeBy(5_000)
        compose.mainClock.autoAdvance = true
        assertTrue("Nothing is loaded, so no player opens", !playerShown())
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.waitForIdle()
        assertTrue("A song that starts later does not open the player by itself", !playerShown())
    }
}
