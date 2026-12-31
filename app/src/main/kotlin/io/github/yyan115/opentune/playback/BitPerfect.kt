package io.github.yyan115.opentune.playback

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import androidx.annotation.RequiresApi
import io.github.yyan115.opentune.core.DacChoice
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.formatLabel
import io.github.yyan115.opentune.core.label

/** A USB audio device that is connected. */
data class Dac(val id: Int, val name: String)

/**
 * What Android offers for a bit-perfect connection. Tests put their own devices in its place.
 * [connected], [playing] and [offered] fail when Android gives no answer, so that no answer is
 * never taken for the answer that no USB device or no format is there.
 */
interface MixerPort {
    /** Every USB audio device that is connected. */
    fun connected(): List<Dac>

    /** The USB device that media plays on, or null when another device plays. */
    fun playing(): Dac?
    fun offered(dac: Dac): List<DacFormat>

    /** Asks Android to send media to [dac] unchanged in [format]. False when Android refuses. */
    fun prefer(dac: Dac, format: DacFormat): Boolean

    /** The bit-perfect format that Android holds for [dac] now, or null when it holds none. */
    fun preferred(dac: Dac): DacFormat?

    /** Removes what this app asked of [dac]. Nothing happens when it asked nothing. */
    fun clear(dac: Dac)
}

/**
 * The USB devices that Android said last are connected, in an answer or in a report of a device
 * that came or went. Android does not always answer, and this decides then. The players of the app
 * share one.
 */
class ReportedDacs {
    /** Null until Android said something about its devices. */
    @Volatile var last: List<Dac>? = null
        private set

    @Synchronized fun answered(connected: List<Dac>) {
        last = connected
    }

    @Synchronized fun came(dac: Dac) {
        last = last.orEmpty().filter { it.id != dac.id } + dac
    }

    @Synchronized fun went(dac: Dac) {
        last = last?.filter { it.id != dac.id }
    }
}

/** What became of a request for a bit-perfect connection. */
sealed interface BitPerfectRequest {
    /** The setting is off, or no USB device plays: the output is opened as usual. */
    data object Off : BitPerfectRequest

    /**
     * Android offers no format of the device that holds a song of [songBits] at [sampleRate]
     * unchanged, or no bit-perfect connection takes the stream. The song does not play.
     */
    data class Unavailable(val dac: Dac, val songBits: Int, val sampleRate: Int) : BitPerfectRequest

    /** Android holds [format] for [dac], and the output opens in it. */
    data class Granted(val dac: Dac, val format: DacFormat) : BitPerfectRequest

    /**
     * Android refused [format] for [dac], did not keep it, or gave no answer about its devices. The
     * song does not play until the output is opened again.
     */
    data class Refused(val dac: Dac, val format: DacFormat, val reason: String) : BitPerfectRequest
}

/**
 * The bit-perfect setting that the app asks of Android. Android keeps such a setting after the app
 * is gone, until the app removes it, the device is unplugged or the phone restarts. So it is
 * removed when playback starts and ends, also one that an earlier run of the app left. Every
 * request and every answer of Android is written down through [note], and a call to Android that
 * fails is written down with its error. [reported] holds what Android said before, for a moment in
 * which it does not answer.
 */
class BitPerfectControl(
    private val port: MixerPort,
    private val note: (String) -> Unit = {},
    private val reported: ReportedDacs = ReportedDacs(),
    private val enabled: () -> Boolean
) {
    /**
     * The USB device that media plays on. When Android gave no answer about its devices, [answered]
     * is false and [dac] is the device that it reported before.
     */
    private class Playing(val dac: Dac, val answered: Boolean = true)

    /** Whether the setting is on, whatever device plays. */
    fun on(): Boolean = enabled()

    private fun <T> ask(what: String, fallback: T, call: () -> T): T = try {
        call()
    } catch (error: RuntimeException) {
        //noinspection SilentCatch: note writes the failure to the debug log
        note(
            "bit-perfect: Android failed to $what: " +
                "${error.javaClass.simpleName}${error.message?.let { " ($it)" }.orEmpty()}"
        )
        fallback
    }

    /** Every USB device that is connected, or null when Android gives no answer. */
    private fun usbDevices(): List<Dac>? =
        ask("list the USB devices", null) { port.connected() }?.also(reported::answered)

    /**
     * The USB device that media plays on, or null when another device plays. When Android fails to
     * name the device, a USB device that is connected counts as the one that plays, and when it
     * fails to list the devices as well, one that it reported before. The song would otherwise go
     * to it through the mixer of Android, and only the debug log would say so. Android that never
     * said anything about its devices can hide a USB device, so an unknown one counts then.
     */
    private fun playingDac(): Playing? {
        val named = ask("name the playing device", null) { listOfNotNull(port.playing()) }
        val answer = named ?: usbDevices()
        if (answer != null) return answer.firstOrNull()?.let { Playing(it) }
        val before = reported.last ?: listOf(UNKNOWN)
        return before.firstOrNull()?.let { Playing(it, answered = false) }
    }

    /** A USB device that is connected, as Android says or as it said last, or null. */
    fun connected(): Dac? = (usbDevices() ?: reported.last)?.firstOrNull()

    /**
     * The USB device that an output that opens now asks a bit-perfect connection of: the setting is
     * on and the device plays. Null when no output asks for one.
     */
    fun playing(): Dac? = if (enabled()) playingDac()?.dac else null

    /** Whether an output that opens now asks for a bit-perfect connection. */
    fun wanted(): Boolean = playing() != null

    /**
     * Called before an output opens. Asks for the format that carries a song of [songBits] at
     * [sampleRate] in the channels of [channelMask] unchanged, and reads back what Android holds.
     * Leaves nothing asked when the setting is off, no device plays or the device has no such
     * format. Without an answer about the devices the request is refused, so the player asks again
     * and the song never opens on a guess.
     */
    @Synchronized fun request(sampleRate: Int, channelMask: Int, songBits: Int): BitPerfectRequest {
        val on = enabled()
        val playing = if (on) playingDac() else null
        val dac = playing?.dac
        fun unanswered(dac: Dac) = BitPerfectRequest.Refused(
            dac,
            DacFormat(sampleRate, songBits, channelMask),
            "Android gives no answer about its devices"
        )
        if (playing != null && !playing.answered) return unanswered(playing.dac)
        val offered = dac?.let(::offered)
        if (dac != null && offered == null) return unanswered(dac)
        val format = offered?.let { DacChoice.choose(it, sampleRate, channelMask, songBits) }
        val connected = usbDevices()
        connected.orEmpty().filter { it.id != dac?.id || format == null }.forEach(::clearIfHeld)
        if (dac == null) {
            if (on) note("bit-perfect off: no USB DAC plays")
            return BitPerfectRequest.Off
        }
        if (format == null) {
            // Android has no formats for a device that it does not list, which says nothing about
            // the formats that the device takes.
            if (connected?.any { it.id == dac.id } != true) return unanswered(dac)
            note(
                "bit-perfect unavailable: no ${formatLabel(
                    songBits,
                    sampleRate
                )} format on ${dac.name}"
            )
            return BitPerfectRequest.Unavailable(dac, songBits, sampleRate)
        }
        return hold(dac, format)
    }

    /**
     * The bit-perfect formats of [dac], or null when Android gives no answer. Android hands over no
     * list of formats also for a device that has none. So when it names the device that plays after
     * that and still lists no format, the device has none.
     */
    private fun offered(dac: Dac): List<DacFormat>? {
        formats(dac)?.let { return it }
        val named = ask("name the playing device", null) { listOfNotNull(port.playing()) }
        if (named.isNullOrEmpty()) return null
        return formats(dac).orEmpty()
    }

    /** The bit-perfect formats of [dac], or null when Android gives no list of its formats. */
    fun formats(dac: Dac): List<DacFormat>? =
        ask("list the formats of ${dac.name}", null) { port.offered(dac) }

    /** Asks Android to send media to [dac] in [format], and reads back what it holds. */
    private fun hold(dac: Dac, format: DacFormat): BitPerfectRequest {
        note("bit-perfect requested: ${dac.name}, ${format.label()}")
        if (!ask("set ${format.label()}", false) { port.prefer(dac, format) }) {
            return BitPerfectRequest.Refused(dac, format, "Android refused the format")
        }
        val held = ask("read the held format", null) { port.preferred(dac) }
        if (held != format) {
            return BitPerfectRequest.Refused(
                dac,
                format,
                "Android holds ${held?.label() ?: "no format"}"
            )
        }
        note("bit-perfect confirmed by Android: ${format.label()}")
        return BitPerfectRequest.Granted(dac, format)
    }

    /**
     * Called before an output opens for a stream that no bit-perfect connection takes, such as a
     * compressed one. [songBits] and [sampleRate] name the song. Nothing is asked of Android, and
     * what was asked before is removed. The song does not play while a USB device plays and the
     * setting is on.
     */
    @Synchronized fun refuse(sampleRate: Int, songBits: Int): BitPerfectRequest {
        val dac = playing()
        release()
        return if (dac == null) {
            BitPerfectRequest.Off
        } else {
            BitPerfectRequest.Unavailable(dac, songBits, sampleRate)
        }
    }

    /**
     * Whether an output that opened in [format] still sends its samples as an output that opens now
     * would. Asked when a player starts again. Android keeps one format of a device for the whole
     * app, so another player of the app that asked for its own format has taken it away, and the
     * samples would go through the mixer. [format] is null for an output that opened through the
     * mixer, which no longer holds once a USB device plays. True while no output asks for a
     * connection.
     *
     * Android keeps the format for the app that asked for it last, and it tells the format and not
     * the app. Another app that asked for the same format during a pause has the connection then.
     * So the format is asked for again, which gives it back to this app and changes nothing when
     * this app had it.
     */
    @Synchronized fun stands(format: DacFormat?): Boolean {
        val dac = playing() ?: return true
        return format != null && carries(dac, format) == true &&
            ask("set ${format.label()}", false) { port.prefer(dac, format) }
    }

    /**
     * Whether Android sends [dac] the samples of an output that opened in [format] unchanged, or
     * null when it gives no answer. Null as [format] is an output that opened through the mixer.
     *
     * Android says that it holds no format also when it fails to answer. So nothing held counts
     * only when Android lists the formats of the device after it and then still holds none.
     */
    @Synchronized fun carries(dac: Dac, format: DacFormat?): Boolean? {
        if (format == null) return false
        fun held() = ask("read the held format", null) { port.preferred(dac) }
        held()?.let { return it == format }
        val listed = offered(dac) ?: return null
        // Android has no formats for a device that it does not list either.
        if (listed.isEmpty() && usbDevices()?.any { it.id == dac.id } != true) return null
        return held() == format
    }

    private fun clearIfHeld(dac: Dac) {
        if (ask("read the held format", null) { port.preferred(dac) } == null) return
        ask("remove the setting", Unit) { port.clear(dac) }
        note("bit-perfect setting removed from ${dac.name}")
    }

    @Synchronized fun release() = usbDevices().orEmpty().forEach(::clearIfHeld)

    private companion object {
        val UNKNOWN = Dac(-1, "unknown device")
    }
}

/** The mixer settings of Android 14 and later. */
@RequiresApi(34)
class AndroidMixerPort(
    private val audio: AudioManager,
    private val attributes: () -> android.media.AudioAttributes
) : MixerPort {
    private fun outputs() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()

    private fun usb(devices: List<AudioDeviceInfo>) =
        devices.filter { isUsb(it.type) }.map { Dac(it.id, it.productName.toString()) }

    private fun device(dac: Dac) = outputs().firstOrNull { isUsb(it.type) && it.id == dac.id }

    /**
     * Android hands over an empty list, and no error, when its audio service does not answer. A
     * phone always has an output, so an empty list is no answer.
     */
    private fun <T> answered(list: List<T>) = list.also {
        check(it.isNotEmpty()) { "an empty list" }
    }

    override fun connected(): List<Dac> = usb(answered(outputs()))

    /**
     * Android 15 also names no device while a Bluetooth device plays. It hides the address of that
     * device from an app without the permission for Bluetooth, and then does not find the device
     * among its outputs. So an empty list is an answer while a Bluetooth device is connected.
     */
    override fun playing(): Dac? {
        val named = audio.getAudioDevicesForAttributes(attributes())
        if (named.isEmpty() && answered(outputs()).any { isBluetooth(it.type) }) return null
        return usb(answered(named)).firstOrNull()
    }

    private fun bitPerfect(dac: Dac): List<AudioMixerAttributes> {
        val device = device(dac) ?: return emptyList()
        return bitPerfect(audio.getSupportedMixerAttributes(device))
    }

    // An empty list comes also from an audio service that does not answer.
    override fun offered(dac: Dac): List<DacFormat> {
        val device = device(dac) ?: return emptyList()
        return bitPerfect(answered(audio.getSupportedMixerAttributes(device))).mapNotNull { mixer ->
            bitsOf(mixer.format.encoding)?.let {
                DacFormat(mixer.format.sampleRate, it, mixer.format.channelMask)
            }
        }
    }

    private fun bitPerfect(listed: List<AudioMixerAttributes>) = listed.filter {
        it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
    }

    /**
     * A format that Android lists for a device: its depth or encoding, its channels, its rate and
     * whether it is bit-perfect.
     */
    data class Listed(
        val depth: String,
        val channels: Int,
        val sampleRate: Int,
        val bitPerfect: Boolean
    )

    /** Every format that Android lists for [dac], bit-perfect or not. */
    fun listed(dac: Dac): List<Listed> {
        val device = device(dac) ?: return emptyList()
        return audio.getSupportedMixerAttributes(device).map { mixer ->
            Listed(
                bitsOf(mixer.format.encoding)?.let { "$it-bit" }
                    ?: "encoding ${mixer.format.encoding}",
                mixer.format.channelCount,
                mixer.format.sampleRate,
                mixer.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
            )
        }.distinct()
    }

    override fun prefer(dac: Dac, format: DacFormat): Boolean {
        val device = device(dac) ?: return false
        val mixer = bitPerfect(dac).firstOrNull {
            it.format.sampleRate == format.sampleRate &&
                it.format.channelMask == format.channelMask &&
                bitsOf(it.format.encoding) == format.bits
        } ?: return false
        return audio.setPreferredMixerAttributes(attributes(), device, mixer)
    }

    override fun preferred(dac: Dac): DacFormat? {
        val device = device(dac) ?: return null
        val mixer = audio.getPreferredMixerAttributes(attributes(), device) ?: return null
        if (mixer.mixerBehavior != AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) return null
        return bitsOf(mixer.format.encoding)?.let {
            DacFormat(mixer.format.sampleRate, it, mixer.format.channelMask)
        }
    }

    override fun clear(dac: Dac) {
        device(dac)?.let { audio.clearPreferredMixerAttributes(attributes(), it) }
    }

    private fun bitsOf(encoding: Int): Int? = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT -> 32
        else -> null
    }

    private fun isUsb(type: Int) =
        type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET

    private fun isBluetooth(type: Int) = PlaybackPath.kind(type) == OutputDevice.BLUETOOTH ||
        type == AudioDeviceInfo.TYPE_BLE_BROADCAST
}
