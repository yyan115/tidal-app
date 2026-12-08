package io.github.yyan115.opentune

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.watch.WatchListenerService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The buttons of a watch reach the player. A companion app such as Gadgetbridge is another app with notification access that takes the first active
 * media session and calls play, pause, next and previous on it. A service of the test package does the same here.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class WatchControlTest {
    @get:Rule(order = -2) val cleanup = LibraryCleanup()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val component get() = "${instrumentation.context.packageName}/${WatchListenerService::class.java.name}"

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().decodeToString() }
    }

    /** Sends a button to the companion app and returns the package whose player got it. */
    private fun press(command: String): String? {
        val done = CountDownLatch(1)
        var result: String? = null
        val intent = Intent(WatchListenerService.ACTION).setPackage(instrumentation.context.packageName).putExtra("command", command)
        app.sendOrderedBroadcast(intent, null, object : BroadcastReceiver() {
            override fun onReceive(context: Context, received: Intent) { result = resultData; done.countDown() }
        }, Handler(Looper.getMainLooper()), Activity.RESULT_OK, null, null)
        done.await(5, TimeUnit.SECONDS)
        return result
    }

    @Before fun playTwoSongs() {
        shell("cmd notification allow_listener $component")
        val songs = (1..3).map { number ->
            val file = File(app.filesDir, "watch-$number.flac")
            instrumentation.context.assets.open("night-walk.flac").use { input -> file.outputStream().use(input::copyTo) }
            Track("local:watch-$number", "Watch Song $number", "Watch test", localUri = Uri.fromFile(file).toString(), durationMs = 30_000)
        }
        songs.forEach(app.library::save)
        compose.runOnIdle { model.clearQueue(); model.settings { it.copy(offline = true, welcomeDone = true, setupPending = false) } }
        compose.waitUntil(10_000) { model.state.value.local.size >= songs.size }
        player = model
        compose.runOnIdle { player.play(songs) }
        compose.waitUntil(25_000) { model.state.value.playback.playing }
        // Android binds the listener a moment after access is given.
        compose.waitUntil(20_000) { press("who") == app.packageName }
    }

    @After fun stop() {
        compose.runOnIdle { model.stopPlayback(); model.settings { it.copy(offline = false) } }
        shell("cmd notification disallow_listener $component")
    }

    private lateinit var player: MainViewModel
    private fun playing() = player.state.value.playback.playing
    private fun index() = player.state.value.playback.index

    /** Waits without the screen, which is not there while the app is in the background. */
    private fun await(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!met()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(100) }
    }

    private fun allButtons() {
        assertEquals(app.packageName, press("pause"))
        await("paused") { !playing() }
        press("play"); await("playing again") { playing() }
        press("next"); await("the next song") { index() == 1 }
        press("previous"); await("the song before") { index() == 0 }
        press("toggle"); await("paused by the one button") { !playing() }
        press("toggle"); await("playing by the one button") { playing() }
    }

    @Test fun theButtonsReachThePlayerWhileTheAppIsOnTheScreen() = allButtons()

    @Test fun theButtonsReachThePlayerWhileTheAppIsInTheBackground() {
        shell("input keyevent KEYCODE_HOME")
        Thread.sleep(1_500)
        try { allButtons() }
        // The app comes back the way the launcher brings it back, so that the rule of the test can close it.
        finally { shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${app.packageName}/${MainActivity::class.java.name}"); Thread.sleep(1_000) }
    }
}
