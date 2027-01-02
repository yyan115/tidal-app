package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.label
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.OutputReads
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * A song whose sound goes to the USB DAC although another device played when its output opened, as
 * after a choice in the output menu of Android. The song gets a bit-perfect output, or it stops
 * and the listener is told. It does not play on through the mixer.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BitPerfectMovedSoundTest {
    private val dac = MadeUpDac(48_000 to 16).apply { elsewhere = true }

    /**
     * The service reads what Android offers when it starts, so the device is there before the
     * screen connects to it.
     */
    @get:Rule(order = -2)
    val device = object : ExternalResource() {
        private val app
            get() = InstrumentationRegistry.getInstrumentation()
                .targetContext.applicationContext as OpenTuneApp
        override fun before() {
            app.mixerPort = dac
        }
        override fun after() {
            app.mixerPort = null
            app.routedDac = OutputReads::usbDac
        }
    }

    @get:Rule(order = -5)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -4)
    val outputs = AndroidOutputs()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private var startedAt = 0L

    @Before fun prepare() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        startedAt = System.currentTimeMillis()
        compose.runOnIdle {
            app.outputStopped.value = null
            model.settings {
                it.copy(
                    offline = true,
                    welcomeDone = true,
                    setupPending = false,
                    equalizer = false,
                    normalization = "off",
                    bitPerfect = true
                )
            }
        }
        compose.awaitThePlayer(model)
    }

    @After fun restore() {
        compose.runOnIdle {
            app.outputStopped.value = null
            model.stopPlayback()
            model.settings { it.copy(offline = false, bitPerfect = false) }
        }
    }

    private fun play() {
        val asset = "usb-dac-16-48.flac"
        val file = File(app.filesDir, asset)
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
            file.outputStream().use(input::copyTo)
        }
        val song = Track(
            "local:$asset",
            "Song that moves",
            "DAC test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 8_000
        ).also(app.library::save)
        compose.runOnIdle { model.play(listOf(song)) }
    }

    private fun lines() = app.debugLog.entries().filter { it.at >= startedAt }.map { it.text }

    // Fixes: Bit-perfect USB output skipped after a switch from Bluetooth
    @Test fun aSongThatMovesToTheDacGoesOnThroughABitPerfectOutput() {
        // Android names the DAC from the moment on in which the sound goes there. An emulator has
        // no DAC, so the answer of the track is made up.
        app.routedDac = {
            dac.elsewhere = false
            dac.connected().single()
        }
        play()
        compose.waitUntil(20_000) { outputs.opened > 1 && outputs.playedMs() > 200 }
        assertEquals("16-bit 48 kHz", dac.held?.label())
        assertNull("The song stopped: ${lines()}", app.outputStopped.value)
        // The new output is the one that plays, and it is not opened again.
        val played = outputs.playedMs()
        compose.waitUntil(10_000) { outputs.playedMs() > played + 1_000 }
        assertEquals("Outputs that opened: ${lines()}", 2, outputs.opened)
        assertTrue(lines().toString(), lines().none { it.startsWith("bit-perfect output reopens") })
    }

    // Fixes: Bit-perfect USB output skipped after a switch from Bluetooth
    @Test fun aSongThatAndroidSendsToTheDacWhileItNamesAnotherDeviceStopsWithTheMessage() {
        app.routedDac = { dac.connected().single() }
        play()
        compose.waitUntil(20_000) { app.outputStopped.value != null || outputs.opened > 2 }
        compose.waitForIdle()
        assertTrue(
            "The message names the format: ${app.outputStopped.value}, ${lines()}",
            compose.onAllNodesWithText("The USB DAC stopped responding at 16-bit 48 kHz.")
                .fetchSemanticsNodes().isNotEmpty()
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertEquals("One more output was tried: ${lines()}", 2, outputs.opened)
        assertEquals(
            "One line says why: ${lines()}",
            1,
            lines().count { it.startsWith("${Fault.BIT_PERFECT_FAILED.text}: 16-bit 48 kHz") }
        )
    }
}
