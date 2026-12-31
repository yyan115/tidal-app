package io.github.yyan115.opentune

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import io.github.yyan115.opentune.playback.AndroidMixerPort
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.Dac
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder

/**
 * The outputs that open for a song while Android does not say which device plays. AudioManager
 * hands over an empty list, and no error, when the audio service of Android does not answer. One
 * such failure empties both the list of the devices and the name of the one that plays. The lists
 * come from AudioManager here and go through the code that reads them in the app.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BitPerfectWithoutAnswersTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val dac = device(AudioDeviceInfo.TYPE_USB_DEVICE)
    private val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    private val headset = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)

    private fun device(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()

    private fun control(): BitPerfectControl {
        val port = if (Build.VERSION.SDK_INT >= 34) {
            AndroidMixerPort(audio) { media }
        } else {
            error("Bit-perfect output needs Android 14")
        }
        return BitPerfectControl(port) { true }
    }

    /** Android lists [listed] and names [named] as the device that media plays on. */
    private fun android(listed: List<AudioDeviceInfo>, named: List<AudioDeviceInfo>) {
        shadowOf(audio).setOutputDevices(listed)
        shadowOf(audio).setAudioDevicesForAttributes(media, ImmutableList.copyOf(named))
    }

    /** How many outputs of Android open for a song of 16 bits. */
    private fun opened(control: BitPerfectControl): Int {
        var opened = 0
        val android = AudioTrackAudioOutputProvider.Builder(context).build()
        val counted = object : ForwardingAudioOutputProvider(android) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) =
                super.getAudioOutput(config).also { opened++ }
        }
        val config = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelMask(12)
            .setBufferSize(19_200).build()
        try {
            BitPerfectOutputProvider(counted, { control }, {}).getAudioOutput(config).release()
        } catch (stopped: AudioOutputProvider.InitializationException) {
            assertEquals("Outputs that opened for a song that stopped: $stopped", 0, opened)
        }
        return opened
    }

    // Fixes the kind (table): Song stopped as unavailable on Bit-perfect USB output when Android gave no list of formats
    // Fixes the kind (table): Gap or stop on Bit-perfect USB output after one missing answer of Android
    @Test fun anEmptyListOfFormatsIsNoAnswerWhileAndroidNamesNoDevice() {
        // Robolectric has no audio service that lists formats, so every list of them is empty. A
        // named device says that the service answers, and none that it does not.
        val answers = listOf(listOf(dac), emptyList(), listOf(dac)).map { named ->
            android(listed = listOf(speaker, dac), named = named)
            control().request(48_000, 12, 16)::class.simpleName
        }
        assertEquals(listOf("Unavailable", "Refused", "Unavailable"), answers)
    }

    // Fixes: Bit-perfect USB output skipped when Android does not report the DAC
    @Test fun noOutputOpensForTheConnectedDacWhileAndroidGivesNoAnswer() {
        val control = control()
        android(listed = listOf(speaker, dac), named = listOf(dac))
        // The service asks for the devices when it starts.
        control.release()
        android(listed = emptyList(), named = emptyList())
        assertEquals("Outputs through the mixer of Android", 0, opened(control))
    }

    // Fixes the kind (table): Bit-perfect USB output skipped when Android does not report the DAC
    @Test fun anOutputOpensOnlyWhenAndroidSaidThatNoUsbDacPlays() {
        val lists = mapOf(
            "the speaker" to listOf(speaker),
            "the speaker and the DAC" to listOf(speaker, dac),
            "the speaker and a headset" to listOf(speaker, headset),
            "the speaker, a headset and the DAC" to listOf(speaker, headset, dac),
            "nothing" to emptyList()
        )
        val names = mapOf(
            "the DAC" to listOf(dac),
            "the speaker" to listOf(speaker),
            "nothing" to emptyList()
        )
        val wrong = mutableListOf<String>()
        for ((before, earlier) in lists) {
            for ((list, listed) in lists) {
                for ((name, named) in names) {
                    val control = control()
                    android(listed = earlier, named = emptyList())
                    control.release()
                    android(listed, named)
                    val opens = when {
                        named.isNotEmpty() -> dac !in named

                        // Android 15 does not name a Bluetooth device that plays.
                        headset in listed -> true

                        listed.isNotEmpty() -> dac !in listed

                        // Android said nothing now, so what it said before decides.
                        else -> earlier.isNotEmpty() && dac !in earlier
                    }
                    val case = "Listed $before before and $list now, and named $name"
                    if (opened(control) != if (opens) 1 else 0) wrong += case
                }
            }
        }
        assertEquals("Cases with an output too many or too few", emptyList<String>(), wrong)
    }
}
