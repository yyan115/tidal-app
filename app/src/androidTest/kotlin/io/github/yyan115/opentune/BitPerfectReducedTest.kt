package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
 * A song that the phone returns with fewer bits than it holds, with a USB DAC and the bit-perfect
 * setting on, from the real player to the message on the screen. A phone that failed the check of
 * the 24-bit output returns a 24-bit song with 16 bits, and every phone returns a 32-bit FLAC file
 * with 24. The DAC of the test offers 16, 24 and 32 bits at the rate of the song, so a bit-perfect
 * connection for the reduced song would be there.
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
        override fun offered(dac: Dac) = listOf(16, 24, 32).map { DacFormat(48_000, it, 12) }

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

    @Before fun aMarkedPhoneWithBitPerfectOutputOn() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        startedAt = System.currentTimeMillis()
        OutputPolicy.state.block("test")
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
        dac.playing = false
        OutputPolicy.state.clear()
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

    /**
     * Waits for the notice that names no bit-perfect output. An output that opens ends the wait as
     * well: the reduced song is then heard.
     */
    private fun stopsWithTheNotice() {
        compose.waitUntil(25_000) {
            shown("Bit-perfect output unavailable") || outputs.opened > 0
        }
        outputs.assertNone(lines())
    }

    // Fixes: 24-bit songs sent as 16-bit on Bit-perfect USB output on some phones
    @Test fun theSongPausesAndTheMessageNamesItsFormat() {
        compose.runOnIdle { model.play(listOf(song("usb-dac-24-48.flac"))) }
        stopsWithTheNotice()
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
        outputs.assertNone(lines())
    }

    // Fixes: 32-bit songs sent as 24-bit on Bit-perfect USB output
    @Test fun aSongOf32BitsThatArrivesAsFloatSamplesPausesWithTheSameMessage() {
        OutputPolicy.state.clear()
        val sample = { index: Int -> index * 1_640_531_527 }
        val songs = listOf(
            song("whole-32-48.flac", SongFiles.flac(32, 48_000, 96_000, sample)),
            song("float-32-48.wav", SongFiles.floatWav(32, 48_000, 96_000) { sample(it) / 3e9 })
        )
        for (song in songs) {
            compose.runOnIdle { model.play(listOf(song)) }
            compose.waitUntil(25_000) {
                app.outputStopped.value != null || lines().any { "no next song" in it }
            }
            compose.waitForIdle()
            assertTrue(
                "${song.title}: ${app.outputStopped.value}, ${lines()}",
                shown("This phone does not support 32-bit 48 kHz.")
            )
            assertFalse("The song is paused", model.state.value.playback.playing)
            compose.runOnIdle { app.outputStopped.value = null }
        }
        outputs.assertNone(lines())
        assertEquals("No format was asked of the DAC", emptyList<DacFormat>(), dac.asked)
        assertEquals(
            "The log names the bits of each: ${lines()}",
            2,
            lines().count { it.endsWith("returns 32-bit 48 kHz with 24 bits, Test DAC plays") }
        )
        assertTrue("The phone is not marked for it", OutputPolicy.state.floatAllowed)
    }

    @Test fun theSongPlaysOnceBitPerfectOutputIsOff() {
        compose.runOnIdle { model.play(listOf(song("usb-dac-24-48.flac"))) }
        stopsWithTheNotice()
        compose.runOnIdle {
            app.outputStopped.value = null
            model.settings { it.copy(bitPerfect = false) }
        }
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(20_000) {
            model.state.value.playback.playing && outputs.playedMs() > 200
        }
    }
}
