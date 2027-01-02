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
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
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

        /** Android gives no answer about its devices at all. */
        @Volatile var silent = false

        /** The DAC takes 16-bit 48 kHz, and Android holds that format when it is asked for. */
        @Volatile var takes = false
        private var held: DacFormat? = null
        override fun connected(): List<Dac> {
            check(!silent) { "no answer" }
            return if (playing) listOf(dac) else emptyList()
        }
        override fun playing(): Dac? {
            check(!unnamed && !silent) { "no answer" }
            return dac.takeIf { playing }
        }
        override fun offered(dac: Dac) =
            listOf(DacFormat(48_000, 16, 12), DacFormat(96_000, 24, 12))

        // An emulator has no output of a DAC, so the sound of a song that the device takes goes to
        // the speaker.
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            if (takes) held = format
            return takes
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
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

    @Before fun needsAndroid14() {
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
        dac.playing = false
        dac.unnamed = false
        dac.silent = false
        dac.takes = false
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
     * Waits for the notice [title]. An output that opens ends the wait as well: the song then goes
     * around the bit-perfect connection.
     */
    private fun stopsWith(title: String) {
        compose.waitUntil(25_000) { shown(title) || outputs.opened > 0 }
        outputs.assertNone(lines())
    }

    // Fixes: Songs playing through the Android mixer while Bit-perfect USB output is on
    @Test fun theSongPausesAndTheMessageNamesItsFormat() {
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-44.flac"))) }
        stopsWith("Bit-perfect output unavailable")
        assertTrue(
            shown("Android offers no bit-perfect format for 16-bit 44.1 kHz on this USB DAC.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertNull(
            "The player blames nothing else, such as the connection",
            model.state.value.playback.error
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
        outputs.assertNone(lines())
    }

    // Fixes: 32-bit songs sent as 24-bit on Bit-perfect USB output
    @Test fun aSongOf32BitsPausesWithAMessageThatNamesItsFormat() {
        val content = SongFiles.wav(32, 96_000, 96_000) { it * 1_640_531_527 }
        val song = song("whole-32-96.wav", content)
        compose.runOnIdle { model.play(listOf(song)) }
        stopsWith("Bit-perfect output unavailable")
        assertTrue(
            "The message names the format: ${app.outputStopped.value}, ${lines()}",
            shown("Android offers no bit-perfect format for 32-bit 96 kHz on this USB DAC.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
    }

    // Fixes: Songs not sent through Bit-perfect USB output in rare cases
    @Test fun aSongForADeviceThatAndroidFailsToNamePausesWithAMessage() {
        dac.unnamed = true
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-48.flac"))) }
        stopsWith("Bit-perfect output failed")
        assertTrue(
            "The message names the format: ${lines()}",
            shown("The USB DAC stopped responding at 16-bit 48 kHz.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertEquals(
            "The connection was tried twice: ${lines()}",
            1,
            lines().count { it.startsWith("bit-perfect output reopens once") }
        )
    }

    private fun current() = model.state.value.playback.track?.title

    /** The song stops with the notice of a connection that failed, after a second try. */
    private fun stopsAsAFailedConnection() {
        assertTrue(
            "The message names the format: ${lines()}",
            shown("The USB DAC stopped responding at 16-bit 48 kHz.")
        )
        assertFalse("The song is paused", model.state.value.playback.playing)
        assertEquals("No other song plays", "Song of usb-dac-16-48.flac", current())
        assertEquals(
            "The connection was tried twice: ${lines()}",
            1,
            lines().count { it.startsWith("bit-perfect output reopens once") }
        )
    }

    // Fixes: Bit-perfect USB output skipped when Android does not report the DAC
    @Test fun aSongPausesWithAMessageWhileAndroidGivesNoAnswerAboutItsDevices() {
        dac.silent = true
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-48.flac"))) }
        stopsWith("Bit-perfect output failed")
        stopsAsAFailedConnection()
    }

    // Fixes: Bit-perfect USB output skipped when Android does not report the DAC
    @Test fun aSongPausesWhenTheSettingIsTurnedOnWhileAndroidGivesNoAnswer() {
        compose.runOnIdle { model.settings { it.copy(bitPerfect = false) } }
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-48.flac"))) }
        compose.waitUntil(20_000) { outputs.playedMs() > 200 }
        dac.silent = true
        val before = outputs.opened
        compose.runOnIdle { model.settings { it.copy(bitPerfect = true) } }
        compose.waitUntil(5_000) { shown("Bit-perfect output failed") || outputs.opened > before }
        assertEquals("Outputs that opened with the setting on: ${lines()}", before, outputs.opened)
        stopsAsAFailedConnection()
    }

    /** A DAC that is lost in a song, and Android does not list its devices in that moment. */
    @Test fun aConnectionThatBreaksWhileAndroidGivesNoAnswerPausesTheSongWithTheMessage() {
        dac.takes = true
        val recorded = app.audioOutputs
        app.audioOutputs = { output ->
            object : ForwardingAudioOutput(recorded(output)) {
                override fun write(
                    buffer: ByteBuffer,
                    encodedAccessUnitCount: Int,
                    presentationTimeUs: Long
                ): Boolean {
                    if (dac.silent) throw AudioOutput.WriteException(-32, false)
                    return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                }
            }
        }
        val songs = listOf(song("usb-dac-16-48.flac"), song("usb-dac-16-44.flac"))
        compose.runOnIdle { model.play(songs) }
        compose.waitUntil(20_000) { outputs.playedMs() > 200 }
        dac.silent = true
        compose.waitUntil(10_000) { app.outputStopped.value != null || current() != songs[0].title }
        compose.waitForIdle()
        stopsAsAFailedConnection()
        assertEquals("Outputs that opened: ${lines()}", 1, outputs.opened)
    }

    @Test fun theSongPlaysOnceBitPerfectOutputIsOff() {
        compose.runOnIdle { model.play(listOf(song("usb-dac-16-44.flac"))) }
        stopsWith("Bit-perfect output unavailable")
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
