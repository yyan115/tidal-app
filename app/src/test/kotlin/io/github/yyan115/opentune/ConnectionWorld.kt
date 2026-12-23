package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenedOutput
import java.lang.reflect.Proxy

/** The events of the bit-perfect connection: the setting, the USB device and the songs. */
enum class ConnectionEvent(val label: String) {
    SET_ON("setOn"),
    SET_OFF("setOff"),
    PLUG("plug"),
    UNPLUG("unplug"),

    /** A song of 16 bits at 44.1 kHz. */
    SONG16("song16"),

    /** A song of 24 bits at 96 kHz, which the player hands over as float samples. */
    SONG24("song24"),

    /** A song of 24 bits at 192 kHz, for which the device has no format. */
    SONG_HIGH("songHi"),

    /** An output that the player asks to offload. */
    SONG_OFFLOAD("songOffload"),

    /** A song of 24 bits while Android refuses the format. */
    REFUSED("song24Refused"),

    /** A song of 24 bits while Android says yes and keeps nothing. */
    FORGOT("song24Forgot"),

    /** A song of 24 bits while the call that names the playing device fails. */
    BROKEN("song24Broken"),

    /** A song of 24 bits while the output does not open. */
    OPEN_FAILS("song24OpenFails"),
    RELEASE("release");

    companion object {
        fun of(label: String) = entries.first { it.label == label }
    }
}

/**
 * The bit-perfect control and the output provider of the app on a USB device that offers 44.1 kHz
 * at 16 bits and 96 kHz at 24 and 32 bits, with Android written as a [MixerPort] that keeps what it
 * is asked, drops it when the device goes, and answers as [ConnectionEvent] says.
 *
 * A state is written as the setting (on or off), then the device (none), or a device that plays
 * with the format that Android holds for it: "dac" for none, "h16" and "h24" for 16 and 24 bits.
 */
@UnstableApi
class ConnectionWorld {
    private val dac = Dac(3, "DAC")
    private val offered = listOf(
        DacFormat(44_100, 16, STEREO),
        DacFormat(96_000, 24, STEREO),
        DacFormat(96_000, 32, STEREO)
    )
    private var connected = emptyList<Dac>()
    private val held = HashMap<Int, DacFormat>()
    private var setting = false
    private var refuse = false
    private var forget = false
    private var broken = false
    private var failToOpen = false
    private val opened = mutableListOf<OpenedOutput>()
    private var unavailable = 0
    private var failed = 0
    private var failedAtOpen = 0

    /** What became of the last song: the output that opened, or why none did. */
    var outcome = "-"
        private set
    val trace = mutableListOf<String>()

    private val port = object : MixerPort {
        override fun connected() = connected
        override fun playing(): Dac? {
            if (broken) throw IllegalStateException("audio service died")
            return connected.firstOrNull()
        }
        override fun offered(dac: Dac) = offered
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            if (!refuse && !forget) held[dac.id] = format
            return !refuse
        }
        override fun preferred(dac: Dac) = held[dac.id]
        override fun clear(dac: Dac) {
            held.remove(dac.id)
        }
    }
    private val control = BitPerfectControl(port, {}) { setting }

    private val base = Proxy.newProxyInstance(
        AudioOutputProvider::class.java.classLoader,
        arrayOf(AudioOutputProvider::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "hasPendingReleases" -> false

            "getAudioOutput" -> {
                if (failToOpen) throw AudioOutputProvider.InitializationException()
                output
            }

            else -> null
        }
    } as AudioOutputProvider

    private val provider = BitPerfectOutputProvider(
        base,
        { control },
        { opened += it },
        object : BitPerfectOutputProvider.Events {
            override fun bitPerfectFailed(
                dac: Dac,
                format: DacFormat,
                reason: String,
                cause: Throwable?
            ) {
                if (cause != null) failedAtOpen++ else failed++
            }

            override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
                unavailable++
            }
        }
    )

    /** The state as the tables name it. */
    fun state(): String {
        val device = when {
            connected.isEmpty() -> "none"
            held.isEmpty() -> "dac"
            else -> "h" + held.values.single().bits
        }
        return (if (setting) "on" else "off") + "." + device
    }

    /** Whether the caller can send [event] in this state. */
    fun sendable(event: ConnectionEvent) = when (event) {
        ConnectionEvent.SET_ON -> !setting
        ConnectionEvent.SET_OFF -> setting
        ConnectionEvent.PLUG -> connected.isEmpty()
        ConnectionEvent.UNPLUG -> connected.isNotEmpty()
        else -> true
    }

    private fun play(encoding: Int, rate: Int, offload: Boolean = false): String {
        val before = Triple(unavailable, failed, failedAtOpen)
        val count = opened.size
        val config = AudioOutputProvider.OutputConfig.Builder().setEncoding(encoding)
            .setSampleRate(rate).setChannelMask(STEREO).setIsOffload(offload).setBufferSize(19_200)
            .build()
        return try {
            provider.getAudioOutput(config)
            opened.last().bitPerfect?.let { "bp" + it.bits } ?: "mixer"
        } catch (error: AudioOutputProvider.InitializationException) {
            //noinspection SilentCatch: the outcome names the reason
            check(opened.size == count) { "An output opened and failed" }
            when {
                unavailable > before.first -> "stop:unavailable"
                failed > before.second -> "stop:refused"
                else -> "stop:open"
            }
        }
    }

    /** The song of [event] as the player asks for its output, with what Android does to it. */
    private fun song(event: ConnectionEvent): String {
        refuse = event == ConnectionEvent.REFUSED
        forget = event == ConnectionEvent.FORGOT
        broken = event == ConnectionEvent.BROKEN
        failToOpen = event == ConnectionEvent.OPEN_FAILS
        return try {
            when (event) {
                ConnectionEvent.SONG16 -> play(C.ENCODING_PCM_16BIT, 44_100)
                ConnectionEvent.SONG_HIGH -> play(C.ENCODING_PCM_FLOAT, 192_000)
                ConnectionEvent.SONG_OFFLOAD -> play(C.ENCODING_PCM_16BIT, 44_100, offload = true)
                else -> play(C.ENCODING_PCM_FLOAT, 96_000)
            }
        } finally {
            refuse = false
            forget = false
            broken = false
            failToOpen = false
        }
    }

    private var openedBefore = 0

    private fun apply(event: ConnectionEvent) {
        outcome = "-"
        openedBefore = opened.size
        when (event) {
            ConnectionEvent.SET_ON -> setting = true

            ConnectionEvent.SET_OFF -> {
                setting = false
                control.release()
            }

            ConnectionEvent.PLUG -> connected = listOf(dac)

            ConnectionEvent.UNPLUG -> {
                connected = emptyList()
                held.clear()
            }

            ConnectionEvent.RELEASE -> control.release()

            else -> outcome = song(event)
        }
    }

    /** Sends [event], and returns what is wrong afterwards, one text for each fault. */
    fun step(event: ConnectionEvent): List<String> {
        trace += event.label
        apply(event)
        return faults(event)
    }

    private fun faults(event: ConnectionEvent): List<String> {
        val found = mutableListOf<String>()
        if (!setting && held.isNotEmpty()) {
            found += "Setting: Android holds a format with the setting off"
        }
        if (connected.isEmpty() && held.isNotEmpty()) {
            found += "Device: Android holds a format for a device that is gone"
        }
        if (event == ConnectionEvent.RELEASE && held.isNotEmpty()) {
            found += "Release: Android holds a format after the release"
        }
        val song = outcome != "-"
        val wanted = setting && connected.isNotEmpty()
        if (song && wanted && outcome == "mixer") {
            found += "Mixer: a song went through the mixer, with the setting on and a USB device"
        }
        if (song && outcome.startsWith("bp")) {
            val format = opened.last().bitPerfect!!
            val bits = if (event == ConnectionEvent.SONG16) 16 else 24
            if (format.bits < bits) {
                found += "Depth: a song of $bits bits opened a connection of ${format.bits}"
            }
            if (held[dac.id] !=
                format
            ) {
                found += "Granted: Android does not hold the format that opened"
            }
            if (!wanted) found += "Granted: a connection opened with no setting or no device"
        }
        if (outcome.startsWith("stop") && opened.size != openedBefore) {
            found += "Stop: an output opened for a song that stopped"
        }
        return found
    }

    private companion object {
        const val STEREO = 12

        /** Does nothing, so every world can have the same one. */
        val output = Proxy.newProxyInstance(
            AudioOutput::class.java.classLoader,
            arrayOf(AudioOutput::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        } as AudioOutput
    }
}
