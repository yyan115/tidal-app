package io.github.yyan115.opentune

import android.media.audiofx.Equalizer
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.OutputFormat
import io.github.yyan115.opentune.playback.OutputPolicy
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every fault of the player, caused in the real player with songs on the device: an output that
 * fails, a file that is gone or damaged, an output check that finds noise, a cover that cannot be
 * read and an equalizer that another app holds.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackFaultsTest {
    @get:Rule(order = -4)
    val widget = PlacedWidget()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val screen = createAndroidComposeRule<MainActivity>()

    private val app get() = screen.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private var since = 0L

    @Before fun prepare() {
        screen.runOnIdle {
            model.stopPlayback()
            model.settings {
                it.copy(offline = true, welcomeDone = true, setupPending = false, equalizer = false)
            }
        }
        since = System.currentTimeMillis()
        screen.awaitThePlayer(model)
    }

    @After fun clean() {
        OutputPolicy.state.clear()
        screen.runOnIdle {
            app.audioOutputs = { it }
            model.stopPlayback()
            model.settings { it.copy(offline = false, equalizer = false) }
        }
    }

    private fun line(fault: Fault) = detailOf(fault, app.faultLine(fault, since))

    private fun song(asset: String, id: String, artwork: String? = null): Track {
        val file = File(app.filesDir, "fault-$asset")
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
            file.outputStream().use(input::copyTo)
        }
        return Track(
            "local:$id",
            "Fault $id",
            "Fault test",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000,
            artwork = artwork
        ).also(app.library::save)
    }

    private fun play(track: Track) = screen.runOnIdle {
        model.play(listOf(track), 0, "", shuffle = false)
    }

    @Test fun anOutputThatFailsIsWrittenAndSoIsTheErrorOfThePlayer() {
        val failing = AtomicBoolean(false)
        screen.runOnIdle {
            app.audioOutputs = { output ->
                object : ForwardingAudioOutput(output) {
                    override fun write(
                        buffer: ByteBuffer,
                        encodedAccessUnitCount: Int,
                        presentationTimeUs: Long
                    ): Boolean {
                        // The code of a device that is gone, as Android gives it when a USB device
                        // is pulled out while it plays.
                        if (failing.get()) throw AudioOutput.WriteException(-32, false)
                        return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                    }
                }
            }
        }
        play(song("night-walk.flac", "output-error"))
        screen.waitUntil(20_000) { model.state.value.playback.playing }
        failing.set(true)
        val output = line(Fault.OUTPUT_ERROR)
        assertTrue(output, output.contains("WriteException"))
        val player = line(Fault.PLAYBACK_ERROR)
        assertTrue(player, player.startsWith("ERROR_CODE_AUDIO_TRACK_WRITE_FAILED"))
    }

    @Test fun aDamagedFileIsWrittenAsADecoderFault() {
        val track = song("night-walk.flac", "damaged")
        val file = File(Uri.parse(track.localUri).path!!)
        val bytes = file.readBytes()
        // The frames after the first second are noise of the same length. The headers of the file
        // stay, so the decoder gets the noise.
        val random = java.util.Random(7)
        for (index in 200_000 until bytes.size) bytes[index] = random.nextInt(256).toByte()
        file.writeBytes(bytes)
        play(track)
        val line = app.faultLine(Fault.DECODER_ERROR, since)
        assertTrue(line, line.isNotBlank())
    }

    @Test fun anOutputCheckThatFindsNoiseIsWrittenAndTheSongStartsAgainIn16Bit() {
        // The player counts as playing before its output opens, so each wait asks for a new one.
        var opened = OutputFormat.opened
        fun heard() = model.state.value.playback.playing && OutputFormat.opened > opened
        play(song("usb-dac-24-48.flac", "float-noise"))
        screen.waitUntil(20_000) { heard() }
        opened = OutputFormat.opened
        // The check of the output calls this when the 24-bit output of a phone gives noise, see
        // OutputSinkTest. The service starts the song again.
        OutputPolicy.state.block("noise in the first frames")
        val line = line(Fault.OUTPUT_FLOAT_REJECTED)
        assertTrue(line, line == "noise in the first frames, restarting with 16-bit decoding")
        screen.waitUntil(20_000) { heard() }
    }

    @Test fun aCoverThatCannotBeReadIsWrittenForTheWidget() {
        play(
            song(
                "usb-dac-16-44.flac",
                "widget-cover",
                artwork = Uri.fromFile(File(app.filesDir, "fault-no-cover.jpg")).toString()
            )
        )
        val line = line(Fault.WIDGET_FAILED)
        assertTrue(
            line,
            line.startsWith("cover not fetched: ") && line.contains("FileNotFoundException")
        )
    }

    @Test fun anEqualizerThatAnotherAppHoldsIsWritten() {
        play(song("night-walk.flac", "equalizer"))
        screen.waitUntil(20_000) { model.state.value.playback.playing }
        var session = C.AUDIO_SESSION_ID_UNSET
        screen.runOnIdle {
            session = checkNotNull(PlaybackService.openSession).player.audioSessionId
        }
        assertNotEquals("The player has a session", C.AUDIO_SESSION_ID_UNSET, session)
        // The app writes the number once for each player. The log keeps its newest 2 MB, so the
        // line of a player that an earlier test started can be gone.
        app.debugLog.entries().lastOrNull { it.text.startsWith("audio session ") }?.let {
            assertEquals("audio session $session", it.text)
        }
        // An equalizer of another app with a higher priority holds the effect of the session, so
        // the one of this app has no control of it.
        val other = Equalizer(Int.MAX_VALUE, session).apply { enabled = true }
        try {
            screen.runOnIdle { model.settings { it.copy(equalizer = true) } }
            val line = line(Fault.EQUALIZER_FAILED)
            assertTrue(line, line.startsWith("session $session: "))
        } finally {
            other.release()
        }
    }
}
