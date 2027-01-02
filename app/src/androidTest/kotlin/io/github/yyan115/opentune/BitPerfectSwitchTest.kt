package io.github.yyan115.opentune

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bit-perfect output only concerns a USB DAC. Turning the setting on or off reopens the output for
 * a connected DAC, and without one the output stays open, so the music does not pause.
 */
// Fixes: Short pause in playback when Bit-perfect USB output is turned on or off without a USB DAC
@UnstableApi
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class BitPerfectSwitchTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val screen = createAndroidComposeRule<MainActivity>()
    private val app get() = screen.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]

    @After fun clean() {
        screen.runOnIdle {
            model.stopPlayback()
            model.settings { it.copy(bitPerfect = false, offline = false) }
        }
        app.mixerPort = null
    }

    @Test fun theSwitchReopensTheOutputOnlyForAConnectedUsbDac() {
        val dac = app.getSystemService(
            AudioManager::class.java
        ).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
        switchBothWays("night-walk.flac", dac)
    }

    /** The phones of the checks have no DAC, so one that is made up stands in for it. */
    @Test fun theSwitchReopensTheOutputForAConnectedDac() {
        app.mixerPort = MadeUpDac(48_000 to 16)
        switchBothWays("usb-dac-16-48.flac", dac = true)
    }

    /** Plays [asset] and turns the setting on and off. A connected [dac] gets a new output. */
    private fun switchBothWays(asset: String, dac: Boolean) {
        val file = File(app.filesDir, "switch.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset)
            .use { input -> file.outputStream().use(input::copyTo) }
        val song = Track(
            "local:switch",
            "Switch Walk",
            "Switch test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000
        ).also(app.library::save)
        screen.runOnIdle {
            model.settings {
                it.copy(
                    offline = true,
                    welcomeDone = true,
                    setupPending = false,
                    bitPerfect = false,
                    equalizer = false,
                    normalization = "off"
                )
            }
        }
        screen.awaitThePlayer(model)
        // A short song stands a few times in the queue, so that it does not end while they switch.
        screen.runOnIdle { model.play(List(4) { song }, 0, "", shuffle = false) }
        screen.waitUntil(20_000) {
            model.state.value.playback.playing && outputs.playedMs() > 200
        }
        for (on in listOf(true, false)) {
            val since = System.currentTimeMillis()
            val before = outputs.opened
            val played = outputs.playedMs()
            screen.runOnIdle { model.settings { it.copy(bitPerfect = on) } }
            val expected = "bit-perfect setting ${if (on) "on" else "off"}: " +
                if (dac) "output reopens for " else "no USB DAC, output kept"
            screen.waitUntil(10_000) {
                app.debugLog.entries().any { it.at >= since && it.text.startsWith(expected) }
            }
            // The song plays on for two seconds by the count of Android, so that an output that was
            // not expected shows too.
            if (dac) screen.waitUntil(20_000) { outputs.opened > before }
            val from = if (dac) 0 else played
            screen.waitUntil(20_000) { outputs.playedMs() > from + 2_000 }
            assertEquals(
                "Outputs opened after the switch ${if (on) "on" else "off"}",
                if (dac) 1 else 0,
                (outputs.opened - before).coerceAtMost(1)
            )
            assertTrue("The music plays on", model.state.value.playback.playing)
            if (!dac) {
                assertEquals("No output opened without a USB DAC", before, outputs.opened)
            }
        }
    }
}
