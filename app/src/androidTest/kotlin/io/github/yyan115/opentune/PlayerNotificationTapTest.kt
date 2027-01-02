package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val LONG_WAIT_MS = 20_000L

/**
 * A tap on the player notification, on the lock screen or on the media controls of Android opens
 * the full player while a song is loaded, playing or paused. With nothing loaded the app opens
 * where it was.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerNotificationTapTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val standardWait = MainActivity.playerWaitMs

    @After fun waitAsTheAppDoes() {
        MainActivity.playerWaitMs = standardWait
    }

    /**
     * The app holds its first picture for the player for two seconds at most, and a busy phone can
     * take longer. A test that judges every frame waits for the player instead of that limit.
     */
    private fun waitForThePlayer() {
        MainActivity.playerWaitMs = LONG_WAIT_MS
    }

    private fun song(): Track {
        val file = File(app.filesDir, "notification-tap.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        return Track(
            "local:notification-tap",
            "Notification Tap",
            "Tap test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000
        ).also(app.library::save)
    }

    /**
     * Whether the full player is open: its title stands on the screen. The player stays composed
     * below the screen while it is closed.
     */
    private fun playerShown() = runCatching {
        compose.onNode(hasTestTag("player-title"), useUnmergedTree = true).assertIsDisplayed()
    }.isSuccess

    /**
     * Sends the intent that the media session gives to the notification and the other media
     * controls of Android.
     */
    private fun tapTheSession() = send(sessionActivity())

    private fun send(tap: android.app.PendingIntent) {
        tap.send(
            instrumentation.targetContext,
            0,
            null,
            null,
            null,
            null,
            BackgroundStart.options()
        )
    }

    private fun sessionActivity(): android.app.PendingIntent {
        val controller = MediaController.Builder(
            instrumentation.targetContext,
            SessionToken(
                instrumentation.targetContext,
                ComponentName(instrumentation.targetContext, PlaybackService::class.java)
            )
        ).buildAsync().get(20, java.util.concurrent.TimeUnit.SECONDS)
        var intent: android.app.PendingIntent? = null
        instrumentation.runOnMainSync {
            intent = controller.sessionActivity
            controller.release()
        }
        return checkNotNull(intent) { "The session has no activity to open" }
    }

    /**
     * What the listener sees at each drawing of the main window of the app: whether the window of
     * the full player is there and fills the screen. The places are read from the semantics of the
     * windows at the moment of the drawing, on the thread that draws.
     */
    private class Frames {
        val covered = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        private var content: android.view.View? = null
        private val listener = android.view.ViewTreeObserver.OnDrawListener {
            covered += playerFills()
        }

        private fun composed(view: android.view.View): List<android.view.View> =
            listOfNotNull(view.takeIf { it is RootForTest }) + (
                (view as? android.view.ViewGroup)?.let { group ->
                    (0 until group.childCount).flatMap { composed(group.getChildAt(it)) }
                }
                    ?: emptyList()
                )

        private fun nodes(node: SemanticsNode): Sequence<SemanticsNode> =
            sequenceOf(node) + node.children.asSequence().flatMap(::nodes)

        private fun playerFills(): Boolean =
            android.view.inspector.WindowInspector.getGlobalWindowViews().flatMap(
                ::composed
            ).any { view ->
                view.isShown && view.height > 0 && nodes(
                    (view as RootForTest).semanticsOwner.unmergedRootSemanticsNode
                ).any { node ->
                    node.config.getOrNull(SemanticsProperties.TestTag) == "player-container" &&
                        node.positionInRoot.y <= 0.5f && node.boundsInRoot.height >= view.height - 1
                }
            }

        fun start(activity: android.app.Activity) {
            content = activity.findViewById<android.view.View>(android.R.id.content).also {
                it.viewTreeObserver.addOnDrawListener(listener)
            }
        }
        fun stop() {
            content?.viewTreeObserver?.removeOnDrawListener(listener)
        }
    }

    private fun play() {
        val track = song()
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }
            model.play(listOf(track))
        }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
    }

    // Fixes: Main screen showing before the full player after a tap on the player notification
    @Test fun everyFrameAfterTheTapShowsTheFullPlayer() {
        play()
        waitForThePlayer()
        val frames = Frames()
        // The frames count from the moment at which the app gets the tap, so the tap goes to the
        // activity itself.
        compose.runOnUiThread {
            frames.start(compose.activity)
            instrumentation.callActivityOnNewIntent(
                compose.activity,
                Intent(
                    compose.activity,
                    MainActivity::class.java
                ).setAction(MainActivity.ACTION_PLAYER)
            )
            compose.activity.window.decorView.invalidate()
        }
        compose.waitUntil(10_000) { playerShown() }
        compose.runOnUiThread {
            compose.activity.findViewById<android.view.View>(android.R.id.content).invalidate()
        }
        compose.waitUntil(10_000) { frames.covered.isNotEmpty() }
        compose.runOnUiThread { frames.stop() }
        assertTrue(
            "The frames after the tap, true where the full player filled the screen: ${frames.covered}",
            frames.covered.all { it }
        )
    }

    // Fixes: Main screen showing before the full player after a tap on the player notification
    @Test fun anAppThatStartsFromTheTapShowsTheFullPlayerInItsFirstFrame() {
        play()
        waitForThePlayer()
        val tap = sessionActivity()
        compose.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        val frames = Frames()
        var opened: MainActivity? = null
        val watcher = object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(
                activity: android.app.Activity,
                state: android.os.Bundle?
            ) {
                if (activity is MainActivity) {
                    opened = activity
                    frames.start(activity)
                }
            }
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(
                activity: android.app.Activity,
                state: android.os.Bundle
            ) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        }
        val application =
            instrumentation.targetContext.applicationContext as android.app.Application
        application.registerActivityLifecycleCallbacks(watcher)
        try {
            send(tap)
            // The rule of the test drives the frames of every screen of the app, so the wait is one
            // of the rule.
            compose.waitUntil(20_000) { frames.covered.size >= 2 }
            instrumentation.runOnMainSync { frames.stop() }
            assertTrue("The app was drawn", frames.covered.isNotEmpty())
            assertTrue(
                "The frames since the start, true where the full player filled the screen: ${frames.covered}",
                frames.covered.all { it }
            )
        } finally {
            application.unregisterActivityLifecycleCallbacks(watcher)
            instrumentation.runOnMainSync { opened?.finish() }
        }
    }

    @Test fun aTapWhileASongPlaysOpensTheFullPlayer() {
        val track = song()
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }
            model.play(listOf(track))
        }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        assertTrue("The full player is closed before the tap", !playerShown())
        tapTheSession()
        compose.waitUntil(10_000) { playerShown() }
    }

    @Test fun aTapWhileTheSongIsPausedOpensTheFullPlayerToo() {
        val track = song()
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }
            model.play(listOf(track))
        }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(10_000) { !model.state.value.playback.playing }
        tapTheSession()
        compose.waitUntil(10_000) { playerShown() }
    }

    @Test fun withNothingLoadedTheAppOpensWhereItWasAndASongStartedLaterDoesNotOpenThePlayer() {
        val track = song()
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }
            model.stopPlayback()
        }
        compose.waitUntil(10_000) { model.state.value.playback.track == null }
        compose.activity.startActivity(
            Intent(compose.activity, MainActivity::class.java).setAction(MainActivity.ACTION_PLAYER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        instrumentation.waitForIdleSync()
        compose.waitForIdle()
        assertTrue("Nothing is loaded, so no player opens", !playerShown())
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.waitForIdle()
        assertTrue("A song that starts later does not open the player by itself", !playerShown())
    }
}
