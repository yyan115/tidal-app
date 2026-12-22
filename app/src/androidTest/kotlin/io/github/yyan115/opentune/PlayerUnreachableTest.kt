package io.github.yyan115.opentune

import android.app.ActivityManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.TimeUnit
import leakcanary.SkipLeakDetection
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A screen that cannot reach the player service writes that. Android refuses the service when it is
 * turned off, as a broken install would. Android drops the running service without ending it when
 * it is turned off, so the service must start again once it is turned on.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerUnreachableTest {
    @get:Rule val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val service get() = ComponentName(app, PlaybackService::class.java)

    /** Connects to the player service, which starts it, and lets go again. */
    private fun connect() {
        val future = MediaController.Builder(app, SessionToken(app, service)).buildAsync()
        val controller = future.get(20, TimeUnit.SECONDS)
        instrumentation.runOnMainSync { controller.release() }
    }

    /**
     * Plays a song through the player service, so that it runs started and in the foreground, as it
     * does while music plays.
     */
    private fun play(): MediaController {
        val file = File(app.filesDir, "unreachable.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        val song = Track(
            "local:unreachable",
            "Unreachable Walk",
            "Player test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000
        )
        app.library.save(song)
        val controller = MediaController.Builder(
            app,
            SessionToken(app, service)
        ).buildAsync().get(20, TimeUnit.SECONDS)
        // Android 15 lets an app start to play only while its screen is open. The song goes on when
        // the screen closes.
        return ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.runOnMainSync {
                controller.setMediaItem(MediaItem.Builder().setMediaId(song.id).build())
                controller.prepare()
                controller.play()
            }
            val end = System.currentTimeMillis() + 20_000
            var playing = false
            while (!playing) {
                instrumentation.runOnMainSync { playing = controller.isPlaying }
                check(playing || System.currentTimeMillis() < end) { "The song did not start" }
                if (!playing) Thread.sleep(100)
            }
            controller
        }
    }

    /** Whether Android counts the player service as running. */
    @Suppress("DEPRECATION")
    private fun running() =
        app.getSystemService(ActivityManager::class.java).getRunningServices(100).any {
            it.service == service
        }

    @SkipLeakDetection(
        "Android drops the service of this test without ending it, so the old service and its " +
            "released player stay in memory until the process ends.",
        "DeviceTest"
    )
    @Test
    fun aScreenThatCannotReachThePlayerIsWritten() {
        // The service plays, as it does whenever the app plays music.
        val playing = play()
        val since = System.currentTimeMillis()
        app.packageManager.setComponentEnabledSetting(
            service,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        try {
            // Android drops the service a moment after it is turned off.
            val end = System.currentTimeMillis() + 20_000
            while (running()) {
                check(System.currentTimeMillis() < end) {
                    "Android kept the service that was turned off"
                }
                Thread.sleep(100)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val line = detailOf(
                    Fault.PLAYER_UNREACHABLE,
                    app.faultLine(Fault.PLAYER_UNREACHABLE, since)
                )
                assertTrue(
                    line,
                    line.contains("SessionToken") || line.contains("Security") ||
                        line.contains("Exception")
                )
                assertTrue(
                    "The screen stays open",
                    scenario.state == androidx.lifecycle.Lifecycle.State.RESUMED
                )
            }
        } finally {
            app.packageManager.setComponentEnabledSetting(
                service,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP
            )
            instrumentation.runOnMainSync { playing.release() }
        }
        // The service starts again once it is turned on.
        connect()
    }
}
