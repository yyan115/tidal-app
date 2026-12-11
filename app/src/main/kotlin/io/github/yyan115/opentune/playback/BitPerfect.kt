package io.github.yyan115.opentune.playback

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import androidx.annotation.RequiresApi
import io.github.yyan115.opentune.core.DacChoice
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.kilohertz

/** A USB audio device that is connected. */
data class Dac(val id: Int, val name: String)

/** What Android offers for a bit-perfect connection. Tests put their own devices in its place. */
interface MixerPort {
    /** Every USB audio device that is connected. */
    fun connected(): List<Dac>
    /** The USB device that media plays on, or null. */
    fun playing(): Dac?
    fun offered(dac: Dac): List<DacFormat>
    /** Asks Android to send media to [dac] unchanged in [format]. False when Android refuses. */
    fun prefer(dac: Dac, format: DacFormat): Boolean
    /** Removes what this app asked of [dac]. Nothing happens when it asked nothing. */
    fun clear(dac: Dac)
}

/**
 * The bit-perfect setting that the app asks of Android. Android keeps such a setting after the app is gone, until the app removes it, the device is
 * unplugged or the phone restarts. So it is removed when playback starts and ends, also one that an earlier run of the app left.
 */
class BitPerfectControl(private val port: MixerPort, private val note: (String) -> Unit = {}, private val enabled: () -> Boolean) {
    /**
     * Called before an output opens. Asks for the format that carries a song of [songBits] at [sampleRate] in the channels of [channelMask]
     * unchanged, and returns it. Returns null, and leaves nothing asked, when the setting is off, no device plays or the device has no such format.
     */
    @Synchronized fun prepare(sampleRate: Int, channelMask: Int, songBits: Int): DacFormat? {
        val dac = if (enabled()) port.playing() else null
        val format = dac?.let { DacChoice.choose(port.offered(it), sampleRate, channelMask, songBits) }
        port.connected().filter { it.id != dac?.id || format == null }.forEach(port::clear)
        val granted = dac != null && format != null && port.prefer(dac, format)
        if (enabled()) note(when {
            dac == null -> "no USB device plays, so the usual way is used"
            format == null -> "${dac.name} takes no format for $songBits bit at ${kilohertz(sampleRate)} kHz, so the usual way is used"
            !granted -> "Android refused ${format.bits} bit at ${kilohertz(sampleRate)} kHz for ${dac.name}"
            else -> "asked ${dac.name} for ${format.bits} bit at ${kilohertz(sampleRate)} kHz"
        })
        return if (granted) format else null
    }

    @Synchronized fun release() = port.connected().forEach(port::clear)
}

/** The mixer settings of Android 14 and later. */
@RequiresApi(34)
class AndroidMixerPort(private val audio: AudioManager, private val attributes: () -> android.media.AudioAttributes) : MixerPort {
    private fun devices() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { isUsb(it.type) }
    private fun device(dac: Dac) = devices().firstOrNull { it.id == dac.id }

    override fun connected(): List<Dac> = runCatching { devices().map { Dac(it.id, it.productName.toString()) } }.getOrDefault(emptyList())

    override fun playing(): Dac? = runCatching {
        audio.getAudioDevicesForAttributes(attributes()).firstOrNull { isUsb(it.type) }?.let { Dac(it.id, it.productName.toString()) }
    }.getOrNull()

    private fun bitPerfect(dac: Dac): List<AudioMixerAttributes> {
        val device = device(dac) ?: return emptyList()
        return audio.getSupportedMixerAttributes(device).filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
    }

    override fun offered(dac: Dac): List<DacFormat> = runCatching {
        bitPerfect(dac).mapNotNull { mixer -> bitsOf(mixer.format.encoding)?.let { DacFormat(mixer.format.sampleRate, it, mixer.format.channelMask) } }
    }.getOrDefault(emptyList())

    override fun prefer(dac: Dac, format: DacFormat): Boolean = runCatching {
        val device = device(dac) ?: return false
        val mixer = bitPerfect(dac).firstOrNull {
            it.format.sampleRate == format.sampleRate && it.format.channelMask == format.channelMask && bitsOf(it.format.encoding) == format.bits
        } ?: return false
        audio.setPreferredMixerAttributes(attributes(), device, mixer)
    }.getOrDefault(false)

    override fun clear(dac: Dac) { runCatching { device(dac)?.let { audio.clearPreferredMixerAttributes(attributes(), it) } } }

    private fun bitsOf(encoding: Int): Int? = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT -> 32
        else -> null
    }

    private fun isUsb(type: Int) = type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET
}
