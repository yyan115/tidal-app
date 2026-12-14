package io.github.yyan115.opentune

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Plays through a real USB DAC on a bit-perfect connection. Runs only on a device that has a USB DAC with bit-perfect formats, such as the
 * emulator of `scripts/usb_dac_emulator.sh`, whose DAC takes 16-bit 48 kHz.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class UsbDacPlaybackTest {
    @get:Rule(order = -3) val emptyPlayer = EmptyPlayer()
    @get:Rule(order = -2) val cleanup = LibraryCleanup()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var app: OpenTuneApp
    private lateinit var model: MainViewModel
    private val audio get() = app.getSystemService(AudioManager::class.java)
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    private fun dac(): AudioDeviceInfo? = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }

    private fun bitPerfectFormats(device: AudioDeviceInfo): List<AudioMixerAttributes> =
        audio.getSupportedMixerAttributes(device).filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }

    private fun song(asset: String, id: String, title: String, quality: String): Track {
        val file = File(app.filesDir, asset)
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input -> file.outputStream().use(input::copyTo) }
        return Track(id, title, "USB DAC test", "USB DAC checks", durationMs = 8_000, localUri = Uri.fromFile(file).toString(), quality = quality)
    }

    private lateinit var bitPerfectSong: Track
    private lateinit var mixerSong: Track

    @Before fun setUp() {
        assumeTrue("Bit-perfect output needs Android 14", Build.VERSION.SDK_INT >= 34)
        app = compose.activity.application as OpenTuneApp
        model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val device = dac()
        assumeTrue("No USB DAC is connected", device != null)
        assumeTrue("The USB DAC offers no bit-perfect format", bitPerfectFormats(device!!).any { it.format.sampleRate == 48_000 && it.format.encoding == AudioFormat.ENCODING_PCM_16BIT })
        bitPerfectSong = song("usb-dac-16-48.flac", "local:usb-dac-16-48", "Sweep 48", "FLAC · 16-bit · 48 kHz")
        mixerSong = song("usb-dac-16-44.flac", "local:usb-dac-16-44", "Sweep 44", "FLAC · 16-bit · 44.1 kHz")
        listOf(bitPerfectSong, mixerSong).forEach(app.library::save)
        compose.waitUntil(10_000) { model.state.value.local.count { it.id.startsWith("local:usb-dac-") } == 2 }
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(offline = false, welcomeDone = true, visualizer = false, equalizer = false, bitPerfect = true) }
        }
    }

    @After fun tearDown() {
        if (::model.isInitialized) compose.runOnIdle { model.stopPlayback(); model.settings { it.copy(bitPerfect = false) } }
    }

    private fun preferred(): AudioMixerAttributes? = dac()?.let { audio.getPreferredMixerAttributes(media, it) }

    private fun playsFor(ms: Long, within: Long = 20_000) {
        val start = System.currentTimeMillis()
        compose.waitUntil(within) { model.position.value >= ms || model.state.value.playback.error != null }
        assertNull("Playback failed: ${model.state.value.playback.error}", model.state.value.playback.error)
        assertTrue("Playback stood still for ${System.currentTimeMillis() - start} ms at ${model.position.value} ms", model.position.value >= ms)
    }

    @Test fun aSongInAFormatOfTheDacPlaysBitPerfect() {
        compose.runOnIdle { model.play(listOf(bitPerfectSong), 0, "", shuffle = false) }
        playsFor(3_000)
        val mixer = preferred()
        assertNotNull("Android holds no bit-perfect setting for the DAC", mixer)
        assertEquals(AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT, mixer!!.mixerBehavior)
        assertEquals(48_000, mixer.format.sampleRate)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, mixer.format.encoding)
        assertTrue(app.debugLog.entries().none { it.text.contains("No progress") })
    }

    @Test fun aBitPerfectSongAfterAMixerSongPlays() {
        compose.runOnIdle { model.play(listOf(mixerSong, bitPerfectSong), 0, "", shuffle = false) }
        playsFor(2_000)
        assertNull("A song that the DAC does not take is not bit-perfect", preferred())
        compose.runOnIdle { model.next() }
        compose.waitUntil(10_000) { model.state.value.playback.track?.id == bitPerfectSong.id }
        playsFor(3_000)
        assertEquals(48_000, preferred()?.format?.sampleRate)
        assertTrue(app.debugLog.entries().none { it.text.contains("No progress") })
    }
}
