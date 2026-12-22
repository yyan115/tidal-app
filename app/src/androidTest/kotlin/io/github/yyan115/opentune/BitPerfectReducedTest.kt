package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OutputPolicy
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
 * A 24-bit song on a phone that failed the check of the 24-bit output, with a USB DAC and the
 * bit-perfect setting on, from the real player to the message on the screen. The phone returns the
 * song with 16 bits. The DAC of the test offers 16 and 24 bits at the rate of the song, so a
 * bit-perfect connection for the reduced song would be there.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BitPerfectReducedTest {
    private class FakeDac : MixerPort {
        private val dac = Dac(99, "Test DAC")

        /** The formats that the player asked Android to hold. */
        val asked = mutableListOf<DacFormat>()

        @Volatile var playing = true
        override fun connected() = if (playing) listOf(dac) else emptyList()
        override fun playing() = dac.takeIf { playing }
        override fun offered(dac: Dac) =
            listOf(DacFormat(48_000, 16, 12), DacFormat(48_000, 24, 12))

        // An emulator has no such output to open, so the device takes no format.
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            asked += format
            return false
        }
        override fun preferred(dac: Dac): DacFormat? = null
        override fun clear(dac: Dac) = Unit
    }
    private val dac = FakeDac()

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
        }
    }

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private var startedAt = 0L

    @Before fun aMarkedPhoneWithBitPerfectOutputOn() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        startedAt = System.currentTimeMillis()
        OutputPolicy.state.block("test")
        compose.runOnIdle {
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
    }

    @After fun restore() {
        dac.playing = false
        OutputPolicy.state.clear()
        compose.runOnIdle {
            app.outputStopped.value = null
            model.stopPlayback()
            model.settings { it.copy(offline = false, bitPerfect = false) }
        }
    }

    private fun song(asset: String): Track {
        val file = File(app.filesDir, asset)
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
            file.outputStream().use(input::copyTo)
        }
        return Track(
            "local:$asset",
            "Song of $asset",
            "DAC test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 8_000
        ).also(app.library::save)
    }
    private fun lines() = app.debugLog.entries().filter { it.at >= startedAt }.map { it.text }
    private fun shown(text: String) =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    // Fixes: 24-bit songs sent as 16-bit on Bit-perfect USB output on some phones
    @Test fun theSongPausesAndTheMessageNamesItsFormat() {
        val track = song("usb-dac-24-48.flac")
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(25_000) { shown("Bit-perfect output unavailable") }
        assertTrue(
            "The message names the format of the song",
            shown("This phone does not support 24-bit 48 kHz.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertNull(
            "The player blames nothing else, such as the connection",
            model.state.value.playback.error
        )
        assertEquals("No format was asked of the DAC for the reduced song", 0, dac.asked.size)
        assertEquals(
            "Nothing was sent to the mixer: ${lines()}",
            0,
            lines().count { it.startsWith("output opened in ") }
        )
        assertEquals(
            "One line says why: ${lines()}",
            1,
            lines().count {
                it == "${Fault.BIT_PERFECT_REDUCED.text}: " +
                    "this phone returns 24-bit 48 kHz with 16 bits, Test DAC plays"
            }
        )
        assertEquals(
            "No other try is made: ${lines()}",
            0,
            lines().count { it.startsWith("bit-perfect output reopens") }
        )
        compose.onNode(
            hasText("Close") and hasClickAction() and hasAnyAncestor(isDialog())
        ).performClick()
        compose.waitUntil(5_000) { !shown("Bit-perfect output unavailable") }
        assertFalse("The song stays paused after the message", model.state.value.playback.playing)
    }

    @Test fun theSongPlaysOnceBitPerfectOutputIsOff() {
        val track = song("usb-dac-24-48.flac")
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(25_000) { shown("Bit-perfect output unavailable") }
        compose.runOnIdle {
            app.outputStopped.value = null
            model.settings { it.copy(bitPerfect = false) }
        }
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(20_000) {
            model.state.value.playback.playing && model.position.value > 200
        }
    }
}
