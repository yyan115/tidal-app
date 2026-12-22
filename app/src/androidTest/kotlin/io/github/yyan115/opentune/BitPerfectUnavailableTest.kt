package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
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
 * A song for which Android has no bit-perfect format of the USB DAC, from the real player to the
 * message on the screen. The DAC is one of the test, which offers 48 and 96 kHz and no 44.1 kHz, as
 * the one of a listener on an Oppo phone does. It offers no 32 bits.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BitPerfectUnavailableTest {
    private class FakeDac : MixerPort {
        private val dac = Dac(99, "Test DAC")

        @Volatile var playing = true

        /** Android fails to say which device plays. */
        @Volatile var unnamed = false
        override fun connected() = if (playing) listOf(dac) else emptyList()
        override fun playing(): Dac? {
            check(!unnamed) { "no answer" }
            return dac.takeIf { playing }
        }
        override fun offered(dac: Dac) =
            listOf(DacFormat(48_000, 16, 12), DacFormat(96_000, 24, 12))

        // The test plays no song that this device takes, because an emulator has no such output to
        // open.
        override fun prefer(dac: Dac, format: DacFormat) = false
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

    @Before fun needsAndroid14() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        startedAt = System.currentTimeMillis()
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
        dac.unnamed = false
        compose.runOnIdle {
            app.outputStopped.value = null
            model.stopPlayback()
            model.settings { it.copy(offline = false, bitPerfect = false) }
        }
    }

    private fun song(asset: String): Track {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        return song(asset, assets.open(asset).use { it.readBytes() })
    }

    private fun song(name: String, content: ByteArray): Track {
        val file = File(app.filesDir, name).apply { writeBytes(content) }
        return Track(
            "local:$name",
            "Song of $name",
            "DAC test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 8_000
        ).also(app.library::save)
    }
    private fun lines() = app.debugLog.entries().filter { it.at >= startedAt }.map { it.text }
    private fun shown(text: String) =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    // Fixes: Songs playing through the Android mixer while Bit-perfect USB output is on
    @Test fun theSongPausesAndTheMessageNamesItsFormat() {
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-44.flac"))) }
        compose.waitUntil(25_000) { shown("Bit-perfect output unavailable") }
        assertTrue(
            shown("Android offers no bit-perfect format for 16-bit 44.1 kHz on this USB DAC.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertNull(
            "The player blames nothing else, such as the connection",
            model.state.value.playback.error
        )
        assertEquals(
            "Nothing was sent to the mixer: ${lines()}",
            0,
            lines().count { it.startsWith("output opened in ") }
        )
        assertEquals(
            "One line says why: ${lines()}",
            1,
            lines().count {
                it == "${Fault.BIT_PERFECT_UNAVAILABLE.text}: no 16-bit 44.1 kHz format on Test DAC"
            }
        )
        assertEquals(
            "No other try is made: ${lines()}",
            0,
            lines().count { it.startsWith("bit-perfect output reopens") }
        )
        compose.onNodeWithText("View debug log").assertExists()
        compose.onNode(
            hasText("Close") and hasClickAction() and hasAnyAncestor(isDialog())
        ).performClick()
        compose.waitUntil(5_000) { !shown("Bit-perfect output unavailable") }
        assertFalse("The song stays paused after the message", model.state.value.playback.playing)
        assertNull(model.state.value.playback.error)
    }

    // Fixes: 32-bit songs sent as 24-bit on Bit-perfect USB output
    @Test fun aSongOf32BitsPausesWithAMessageThatNamesItsFormat() {
        val content = SongFiles.wav(32, 96_000, 96_000) { it * 1_640_531_527 }
        val song = song("whole-32-96.wav", content)
        compose.runOnIdle { model.play(listOf(song)) }
        compose.waitUntil(25_000) { app.outputStopped.value != null }
        compose.waitForIdle()
        assertTrue(
            "The message names the format: ${app.outputStopped.value}, ${lines()}",
            shown("Android offers no bit-perfect format for 32-bit 96 kHz on this USB DAC.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertEquals(
            "Nothing was sent to the mixer: ${lines()}",
            0,
            lines().count { it.startsWith("output opened in ") }
        )
    }

    // Fixes: Songs not sent through Bit-perfect USB output in rare cases
    @Test fun aSongForADeviceThatAndroidFailsToNamePausesWithAMessage() {
        dac.unnamed = true
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-48.flac"))) }
        // The position alone can be the one of the song of an earlier test, so the wait also ends
        // when this song plays, which the checks below then report.
        compose.waitUntil(25_000) {
            shown("Bit-perfect output failed") ||
                (model.state.value.playback.playing && model.position.value > 200)
        }
        assertTrue(
            "The message names the format: ${lines()}",
            shown("The USB DAC stopped responding at 16-bit 48 kHz.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertEquals(
            "Nothing was sent to the mixer: ${lines()}",
            0,
            lines().count { it.startsWith("output opened in ") }
        )
        assertEquals(
            "The connection was tried twice: ${lines()}",
            1,
            lines().count { it.startsWith("bit-perfect output reopens once") }
        )
    }

    @Test fun theSongPlaysOnceBitPerfectOutputIsOff() {
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-44.flac"))) }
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
