package io.github.yyan115.opentune

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.net.Uri
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.AndroidMixerPort
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The calls of Android 14 that the test makes. They stand apart from the test class, so that the
 * class loads on older versions of Android, where the test is skipped.
 */
@androidx.annotation.RequiresApi(34)
private object MixerProbe {
    fun offers16Bit48(audio: AudioManager, device: AudioDeviceInfo) =
        audio.getSupportedMixerAttributes(device)
            .any {
                it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                    it.format.sampleRate == 48_000 &&
                    it.format.encoding == AudioFormat.ENCODING_PCM_16BIT
            }

    fun preferredRate(audio: AudioManager, media: AudioAttributes, device: AudioDeviceInfo): Int? =
        audio.getPreferredMixerAttributes(media, device)?.takeIf {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
        }?.format?.sampleRate

    /**
     * Android as it is, which names another device than the DAC as the one that plays while
     * [elsewhere] says so.
     */
    fun port(audio: AudioManager, media: AudioAttributes, elsewhere: () -> Boolean): MixerPort {
        val android = AndroidMixerPort(audio) { media }
        return object : MixerPort by android {
            override fun playing(): Dac? = if (elsewhere()) null else android.playing()
        }
    }
}

/**
 * Plays through a real USB DAC. Runs only where the run names how its DAC answers a bit-perfect
 * request, with `-e usbDac plays` or `-e usbDac refuses`. A job of every night connects a DAC
 * in software that takes 16-bit 48 kHz and runs the tests with both answers (see
 * `scripts/check_usb_dac.sh`). A phone without full bit-perfect support refuses the bit-perfect
 * output as well, or opens it and then fails to take the audio.
 */
@UnstableApi
@SdkSuppress(minSdkVersion = 34)
@RunWith(AndroidJUnit4::class)
class UsbDacPlaybackTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var app: OpenTuneApp
    private lateinit var model: MainViewModel
    private val expected: String? = InstrumentationRegistry.getArguments().getString("usbDac")
    private val audio get() = app.getSystemService(AudioManager::class.java)
    private val media = AudioAttributes.Builder().setUsage(
        AudioAttributes.USAGE_MEDIA
    ).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private lateinit var bitPerfectSong: Track
    private lateinit var mixerSong: Track

    private fun dac(): AudioDeviceInfo? = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

    private fun song(asset: String, id: String, title: String, quality: String): Track {
        val file = File(app.filesDir, asset)
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
            file.outputStream().use(input::copyTo)
        }
        return Track(
            id,
            title,
            "USB DAC test",
            "USB DAC checks",
            durationMs = 8_000,
            localUri = Uri.fromFile(file).toString(),
            quality = quality
        )
    }

    /** What the log of Android says from the start of a test, read as the shell may read it. */
    private fun systemLog(since: String): String {
        val result = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
            "logcat -d -v time -T '$since'"
        )
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use {
            it.readText()
        }
    }

    private fun now(): String = java.text.SimpleDateFormat(
        "MM-dd HH:mm:ss.SSS",
        java.util.Locale.ROOT
    ).format(java.util.Date())

    /** The lines of the debug log that this test wrote: the log keeps the lines of earlier runs. */
    private var startedAt = 0L
    private fun entries() = app.debugLog.entries().filter { it.at >= startedAt }
    private fun lines(): List<String> = DebugLog.format(entries(), names = true)
    private fun logged(text: String) = entries().count { it.text.contains(text) }

    @Before fun setUp() {
        assumeTrue(
            "The run does not say how its USB DAC answers",
            expected == "plays" || expected == "refuses"
        )
        app = compose.activity.application as OpenTuneApp
        model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        startedAt = System.currentTimeMillis()
        val device = dac()
        assertNotNull("The run says that a USB DAC is connected, and none is", device)
        assertTrue(
            "The USB DAC offers no bit-perfect 16-bit 48 kHz",
            MixerProbe.offers16Bit48(audio, device!!)
        )
        bitPerfectSong =
            song("usb-dac-16-48.flac", "local:usb-dac-16-48", "Sweep 48", "FLAC · 16-bit · 48 kHz")
        mixerSong = song(
            "usb-dac-16-44.flac",
            "local:usb-dac-16-44",
            "Sweep 44",
            "FLAC · 16-bit · 44.1 kHz"
        )
        listOf(bitPerfectSong, mixerSong).forEach(app.library::save)
        compose.waitUntil(10_000) {
            model.state.value.local.count { it.id.startsWith("local:usb-dac-") } == 2
        }
        compose.runOnIdle {
            model.clearQueue()
            app.outputStopped.value = null
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    visualizer = false,
                    equalizer = false,
                    bitPerfect = true
                )
            }
        }
    }

    @After fun tearDown() {
        if (!::model.isInitialized) return
        compose.runOnIdle {
            model.stopPlayback()
            app.outputStopped.value = null
            model.settings { it.copy(bitPerfect = false) }
        }
        app.mixerPort = null
    }

    /**
     * The sample rate of the bit-perfect setting that Android holds for the DAC, or null when it
     * holds none.
     */
    private fun preferredRate(): Int? = dac()?.let { MixerProbe.preferredRate(audio, media, it) }

    private fun playsFor(ms: Long, within: Long = 20_000) {
        compose.waitUntil(within) {
            outputs.playedMs() >= ms || model.state.value.playback.error != null ||
                app.outputStopped.value != null
        }
        assertNull(
            "Playback failed: ${model.state.value.playback.error}",
            model.state.value.playback.error
        )
        assertNull("The output stopped:\n" + lines().joinToString("\n"), app.outputStopped.value)
        assertTrue(
            "Playback stood still at ${outputs.playedMs()} ms:\n" + lines().joinToString("\n"),
            outputs.playedMs() >= ms
        )
    }

    @Test fun aSongInAFormatThatTheDacDoesNotTakeStopsWithTheMessageAndNeverPlaysThroughTheMixer() {
        compose.runOnIdle { model.play(listOf(mixerSong), 0, "", shuffle = false) }
        compose.waitUntil(30_000) { app.outputStopped.value != null }
        assertEquals(OutputStop.BitPerfectUnavailable("16-bit 44.1 kHz"), app.outputStopped.value)
        assertNull(
            "A song that the DAC does not take leaves no bit-perfect setting",
            preferredRate()
        )
        val log = lines().joinToString("\n")
        assertEquals(log, 1, logged(Fault.BIT_PERFECT_UNAVAILABLE.text))
        assertNull(
            "The player blames nothing else, such as the connection",
            model.state.value.playback.error
        )
        assertEquals("No output opened for the song:\n$log", 0, logged("output opened in "))
        compose.onNode(
            hasText("Android offers no bit-perfect format for 16-bit 44.1 kHz on this USB DAC."),
            useUnmergedTree = true
        ).assertExists()
    }

    // Fixes: Bit-perfect USB output skipped after a switch from Bluetooth
    @Test fun aSongThatAndroidSendsToTheDacWhileItNamesAnotherDeviceStopsWithTheMessage() {
        app.mixerPort = MixerProbe.port(audio, media) { true }
        compose.runOnIdle { model.play(listOf(bitPerfectSong), 0, "", shuffle = false) }
        compose.waitUntil(30_000) {
            app.outputStopped.value != null || outputs.playedMs() > 3_000
        }
        val log = lines().joinToString("\n")
        assertEquals(
            "Why the song stopped, with ${outputs.playedMs()} ms played:\n$log",
            OutputStop.BitPerfect("16-bit 48 kHz"),
            app.outputStopped.value
        )
        assertEquals("One more output was tried:\n$log", 2, outputs.opened)
        assertFalse("The song is paused", model.state.value.playback.playing)
    }

    // Fixes: Bit-perfect USB output skipped after a switch from Bluetooth
    @Test fun aSongThatMovesFromTheSpeakerToTheDacDoesNotPlayOnThroughTheMixer() {
        val speaker = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .first { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val moved = AtomicBoolean()
        app.mixerPort = MixerProbe.port(audio, media) { !moved.get() }
        val recorded = app.audioOutputs
        val first = AtomicReference<AudioOutput>()
        app.audioOutputs = { output ->
            recorded(output).also {
                if (first.compareAndSet(null, it)) it.setPreferredDevice(speaker)
            }
        }
        compose.runOnIdle { model.play(listOf(bitPerfectSong), 0, "", shuffle = false) }
        playsFor(1_000)
        assertEquals("The song plays on the speaker", 1, outputs.opened)
        // Android moves the sound of the open output to the DAC.
        moved.set(true)
        first.get().setPreferredDevice(dac())
        if (expected == "plays") {
            // The song goes on in a bit-perfect output of its own.
            compose.waitUntil(30_000) {
                app.outputStopped.value != null || logged(", bit-perfect, USB ") >= 1
            }
            playsFor(3_000)
            val last = entries().last { it.text.startsWith("output opened in ") }
            assertTrue(last.text, last.text.contains(", bit-perfect, USB "))
            assertEquals(48_000, preferredRate())
        } else {
            compose.waitUntil(30_000) {
                app.outputStopped.value != null || outputs.playedMs() > 5_000
            }
            assertEquals(
                "Why the song stopped, with ${outputs.playedMs()} ms played:\n" +
                    lines().joinToString("\n"),
                OutputStop.BitPerfect("16-bit 48 kHz"),
                app.outputStopped.value
            )
        }
        val log = lines().joinToString("\n")
        // Android can send the next output to the speaker once more before the DAC gets it. The app
        // notices an output through the mixer once.
        assertTrue(log, logged("bit-perfect output missing: ") in 1..logged(", mixer, "))
        assertTrue(log, logged("bit-perfect requested: ") >= 1)
    }

    @Test fun theSameSongPlaysOnTheDacThroughTheMixerWhileBitPerfectOutputIsOff() {
        compose.runOnIdle {
            model.settings { it.copy(bitPerfect = false) }
            model.play(listOf(mixerSong), 0, "", shuffle = false)
        }
        playsFor(2_000)
        assertTrue(
            lines().joinToString("\n"),
            entries().any {
                it.text.startsWith("output opened in ") && it.text.contains(", mixer, USB ")
            }
        )
    }

    @Test fun aSongInAFormatOfTheDacPlaysBitPerfectOrStopsWithTheMessage() {
        compose.runOnIdle { model.play(listOf(bitPerfectSong), 0, "", shuffle = false) }
        if (expected == "plays") {
            playsFor(3_000)
            assertEquals(48_000, preferredRate())
            assertTrue(
                lines().joinToString("\n"),
                logged("bit-perfect confirmed by Android: 16-bit 48 kHz") >= 1
            )
            return
        }
        compose.waitUntil(30_000) { app.outputStopped.value != null }
        assertEquals(OutputStop.BitPerfect("16-bit 48 kHz"), app.outputStopped.value)
        val log = lines().joinToString("\n")
        assertEquals(
            "The output opens again once before the app gives up:\n$log",
            1,
            logged("bit-perfect output reopens once")
        )
        assertEquals(log, 1, logged(Fault.BIT_PERFECT_FAILED.text))
        assertTrue(
            "Both tries failed at the bit-perfect output, by a refusal or by an error of the output:\n$log",
            logged(Fault.BIT_PERFECT_REFUSED.text) >= 2 || logged(Fault.OUTPUT_ERROR.text) >= 2
        )
        assertEquals(
            "A refused bit-perfect output is never retried as a passing fault:\n$log",
            0,
            logged("${Fault.PLAYBACK_ERROR.text}:")
        )
        assertTrue(
            "The song never plays through the mixer in place of bit-perfect output",
            entries().none {
                it.text.contains("from local file") && it.text.contains(", mixer, ") &&
                    it.song?.id == bitPerfectSong.id
            }
        )
        assertNull("The app leaves the DAC as it found it", preferredRate())
        compose.onNode(hasText("Bit-perfect output failed"), useUnmergedTree = true).assertExists()
        compose.onNode(
            hasText("The USB DAC stopped responding at 16-bit 48 kHz."),
            useUnmergedTree = true
        ).assertExists()
    }

    @Test fun everySampleOfASongReachesTheDacUnchanged() {
        assumeTrue("The DAC refuses bit-perfect output", expected == "plays")
        // Every sample differs from the one before it, so one that was changed or left out shows.
        fun sample(index: Int) = ((index * 7_919L + 1_000) % 60_001).toInt() - 30_000
        val file = File(app.filesDir, "usb-dac-samples.wav")
        file.writeBytes(SongFiles.wav(16, 48_000, 48_000 * 8, ::sample))
        val song = bitPerfectSong.copy(
            id = "local:usb-dac-samples",
            title = "Samples",
            localUri = Uri.fromFile(file).toString(),
            quality = "WAV · 16-bit · 48 kHz"
        )
        app.library.save(song)
        compose.runOnIdle { model.play(listOf(song), 0, "", shuffle = false) }
        playsFor(4_000)
        val heard = SoftwareDac.heard()
        val late = SoftwareDac.late()
        assertTrue("The DAC got ${heard.size} samples", heard.size > 3 * 2 * 48_000)
        // Android sends 5 ms at a time. Within two of them around a moment at which it was late,
        // some can be missing or come in another order.
        assertEquals(
            "Where the song does not go on, with Android late at $late",
            emptyList<Int>(),
            SoftwareDac.breaks(heard, ::sample).filter { at -> late.none { abs(it - at) <= 960 } }
        )
        val first = SoftwareDac.first(heard)
        android.util.Log.i("USBDAC", "START silence=$first song=${SoftwareDac.place(heard, first, 0, ::sample)}")
        compose.runOnIdle { model.seek(5_000) }
        Thread.sleep(2_000)
        val again = SoftwareDac.heard()
        val from = SoftwareDac.first(again)
        android.util.Log.i("USBDAC", "SEEK silence=$from song=${SoftwareDac.place(again, from, 480_000, ::sample)} asked=480000")
    }

    @Test fun theBitPerfectRequestComesAfterTheOutputOfTheEarlierSongIsReleased() {
        compose.runOnIdle {
            model.settings { it.copy(bitPerfect = false) }
            model.play(listOf(bitPerfectSong), 0, "", shuffle = false)
        }
        playsFor(2_000)
        val since = now()
        // The setting closes the output that plays through the mixer and opens a bit-perfect one
        // for the same song.
        compose.runOnIdle { model.settings { it.copy(bitPerfect = true) } }
        // Android closes a clashing output while the app asks, so its line is written before the
        // app hears the answer.
        compose.waitUntil(30_000) {
            logged("bit-perfect confirmed by Android") + logged(Fault.BIT_PERFECT_REFUSED.text) >= 1
        }
        val system = systemLog(since)
        val clash = system.lines().filter { it.contains("still active on output") }
        assertTrue(
            "Android had to close an output that still played when the app asked for bit-perfect " +
                "output:\n${clash.joinToString("\n")}",
            clash.isEmpty()
        )
    }
}
