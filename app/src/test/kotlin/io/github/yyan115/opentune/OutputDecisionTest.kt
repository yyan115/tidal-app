package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.DacTable
import io.github.yyan115.opentune.playback.BitPerfectControl
import io.github.yyan115.opentune.playback.BitPerfectOutputProvider
import io.github.yyan115.opentune.playback.BitPerfectRequest
import io.github.yyan115.opentune.playback.BitPerfectUnavailableException
import io.github.yyan115.opentune.playback.Dac
import io.github.yyan115.opentune.playback.MixerPort
import io.github.yyan115.opentune.playback.OpenedOutput
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.experimental.runners.Enclosed
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

private class DecisionPort(
    private val dac: Dac,
    private val usbPlays: Boolean,
    private val formats: List<DacFormat>,
    private val answer: String
) : MixerPort {
    private var held: DacFormat? = null
    override fun connected() = listOf(dac)
    override fun playing() = dac.takeIf { usbPlays }
    override fun offered(dac: Dac) = formats
    override fun prefer(dac: Dac, format: DacFormat): Boolean {
        when (answer) {
            "REFUSES" -> return false
            "FORGETS" -> Unit
            "HOLDS_OTHER" -> held = DacFormat(44_100, 16, 12)
            else -> held = format
        }
        return true
    }

    override fun preferred(dac: Dac) = held
    override fun clear(dac: Dac) {
        held = null
    }

    fun holds() = held != null
}

private val noOutput = Proxy.newProxyInstance(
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

private val encodings = mapOf(
    "16-bit" to C.ENCODING_PCM_16BIT,
    "float" to C.ENCODING_PCM_FLOAT,
    "24-bit" to C.ENCODING_PCM_24BIT,
    "32-bit" to C.ENCODING_PCM_32BIT,
    "8-bit" to C.ENCODING_PCM_8BIT
)

/**
 * What the provider does with a request for an output, in the words of the tables. A song that
 * stops is told to the service with its depth and rate, which the message on the screen names.
 */
private fun outcome(
    encoding: Int,
    rate: Int,
    mask: Int,
    setting: Boolean,
    formats: List<DacFormat>,
    offload: Boolean = false,
    tunneling: Boolean = false
): String {
    val opened = mutableListOf<OpenedOutput>()
    val base = Proxy.newProxyInstance(
        AudioOutputProvider::class.java.classLoader,
        arrayOf(AudioOutputProvider::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "hasPendingReleases" -> false
            "getAudioOutput" -> noOutput
            else -> null
        }
    } as AudioOutputProvider
    val port = DecisionPort(Dac(3, "DAC"), true, formats, "KEEPS")
    var message: String? = null
    val provider = BitPerfectOutputProvider(
        base,
        { BitPerfectControl(port) { setting } },
        { opened += it },
        object : BitPerfectOutputProvider.Events {
            override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
                message = "unavailable $songBits-bit $sampleRate Hz"
            }
        }
    )
    val config = AudioOutputProvider.OutputConfig.Builder().setEncoding(encoding)
        .setSampleRate(rate).setChannelMask(mask).setBufferSize(19_200)
        .setIsOffload(offload).setIsTunneling(tunneling).build()
    return try {
        provider.getAudioOutput(config)
        val output = opened.single()
        val format = output.bitPerfect
        if (format == null) {
            "mixer ${encodings.entries.first { it.value == output.encoding }.key}"
        } else {
            "bit-perfect ${format.bits}-bit ${format.sampleRate} Hz"
        }
    } catch (stopped: AudioOutputProvider.InitializationException) {
        check(stopped.cause is BitPerfectUnavailableException) { "Stopped for ${stopped.cause}" }
        check(opened.isEmpty()) { "The song stopped and an output opened" }
        "stops: $message"
    }
}

/**
 * What the app does with a song on a USB DAC, as tables. Each row of a table is one test, and the
 * rows are every combination of the inputs. While bit-perfect output is on, no row ends at the
 * mixer of Android: the song goes out on a bit-perfect connection, or it stops with a message.
 */
@UnstableApi
@RunWith(Enclosed::class)
class OutputDecisionTest {
    /**
     * The decision of [BitPerfectControl] for a song of 24 bits at 96 kHz in stereo: the setting,
     * whether a USB device plays, whether the device offers a format for the song, and how Android
     * answers the request.
     */
    @RunWith(Parameterized::class)
    class Control(private val row: String) {
        @Test fun theRequestEndsAsTheTableSays() {
            val (inputs, result) = row.split("|", limit = 2).map(String::trim)
            val (setting, usb, offered, answer) = inputs.split(Regex(" +"))
            val formats = if (offered == "yes") {
                listOf(DacFormat(96_000, 24, 12))
            } else {
                listOf(DacFormat(44_100, 16, 12))
            }
            val port = DecisionPort(Dac(3, "DAC"), usb == "yes", formats, answer)
            val request = BitPerfectControl(port) { setting == "on" }.request(96_000, 12, 24)
            val name = when (request) {
                BitPerfectRequest.Off -> "Off"
                is BitPerfectRequest.Unavailable -> "Unavailable"
                is BitPerfectRequest.Granted -> "Granted"
                is BitPerfectRequest.Refused -> "Refused: ${request.reason}"
            }
            assertEquals(row, result, name + " | " + if (port.holds()) "held" else "clear")
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun rows(): List<Array<Any>> = listOf(
                // The setting, a USB device plays, it offers the format, the answer of Android.
                "off no  no  KEEPS       | Off | clear",
                "off no  no  REFUSES     | Off | clear",
                "off no  no  FORGETS     | Off | clear",
                "off no  no  HOLDS_OTHER | Off | clear",
                "off no  yes KEEPS       | Off | clear",
                "off no  yes REFUSES     | Off | clear",
                "off no  yes FORGETS     | Off | clear",
                "off no  yes HOLDS_OTHER | Off | clear",
                "off yes no  KEEPS       | Off | clear",
                "off yes no  REFUSES     | Off | clear",
                "off yes no  FORGETS     | Off | clear",
                "off yes no  HOLDS_OTHER | Off | clear",
                "off yes yes KEEPS       | Off | clear",
                "off yes yes REFUSES     | Off | clear",
                "off yes yes FORGETS     | Off | clear",
                "off yes yes HOLDS_OTHER | Off | clear",
                "on  no  no  KEEPS       | Off | clear",
                "on  no  no  REFUSES     | Off | clear",
                "on  no  no  FORGETS     | Off | clear",
                "on  no  no  HOLDS_OTHER | Off | clear",
                "on  no  yes KEEPS       | Off | clear",
                "on  no  yes REFUSES     | Off | clear",
                "on  no  yes FORGETS     | Off | clear",
                "on  no  yes HOLDS_OTHER | Off | clear",
                "on  yes no  KEEPS       | Unavailable | clear",
                "on  yes no  REFUSES     | Unavailable | clear",
                "on  yes no  FORGETS     | Unavailable | clear",
                "on  yes no  HOLDS_OTHER | Unavailable | clear",
                "on  yes yes KEEPS       | Granted | held",
                "on  yes yes REFUSES     | Refused: Android refused the format | clear",
                "on  yes yes FORGETS     | Refused: Android holds no format | clear",
                "on  yes yes HOLDS_OTHER | Refused: Android holds 16-bit 44.1 kHz | held"
            ).map { arrayOf<Any>(it) }
        }
    }

    /**
     * The output for a song of 44.1 kHz in stereo: the setting, whether the player asks for
     * offload, whether it asks for tunneling, and the encoding of the song. The device offers 16
     * and 24 bits at that rate and plays on USB. A connection takes 16-bit and float samples, so
     * the song stops in every other encoding, and also when it is offloaded or tunneled.
     */
    @RunWith(Parameterized::class)
    class Provider(private val row: String) {
        @Test fun theOutputOpensAsTheTableSays() {
            val (inputs, result) = row.split("|", limit = 2).map(String::trim)
            val (setting, offload, tunneling, encoding) = inputs.split(Regex(" +"))
            assertEquals(
                row,
                result,
                outcome(
                    encodings.getValue(encoding),
                    44_100,
                    12,
                    setting == "on",
                    listOf(DacFormat(44_100, 16, 12), DacFormat(44_100, 24, 12)),
                    offload == "yes",
                    tunneling == "yes"
                )
            )
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun rows(): List<Array<Any>> = listOf(
                // The setting, offload, tunneling, the encoding of the song.
                "off no  no  16-bit | mixer 16-bit",
                "off no  no  float  | mixer float",
                "off no  no  24-bit | mixer 24-bit",
                "off no  no  32-bit | mixer 32-bit",
                "off no  no  8-bit  | mixer 8-bit",
                "off no  yes 16-bit | mixer 16-bit",
                "off no  yes float  | mixer float",
                "off no  yes 24-bit | mixer 24-bit",
                "off no  yes 32-bit | mixer 32-bit",
                "off no  yes 8-bit  | mixer 8-bit",
                "off yes no  16-bit | mixer 16-bit",
                "off yes no  float  | mixer float",
                "off yes no  24-bit | mixer 24-bit",
                "off yes no  32-bit | mixer 32-bit",
                "off yes no  8-bit  | mixer 8-bit",
                "off yes yes 16-bit | mixer 16-bit",
                "off yes yes float  | mixer float",
                "off yes yes 24-bit | mixer 24-bit",
                "off yes yes 32-bit | mixer 32-bit",
                "off yes yes 8-bit  | mixer 8-bit",
                "on  no  no  16-bit | bit-perfect 16-bit 44100 Hz",
                "on  no  no  float  | bit-perfect 24-bit 44100 Hz",
                "on  no  no  24-bit | stops: unavailable 24-bit 44100 Hz",
                "on  no  no  32-bit | stops: unavailable 32-bit 44100 Hz",
                "on  no  no  8-bit  | stops: unavailable 8-bit 44100 Hz",
                "on  no  yes 16-bit | stops: unavailable 16-bit 44100 Hz",
                "on  no  yes float  | stops: unavailable 24-bit 44100 Hz",
                "on  no  yes 24-bit | stops: unavailable 24-bit 44100 Hz",
                "on  no  yes 32-bit | stops: unavailable 32-bit 44100 Hz",
                "on  no  yes 8-bit  | stops: unavailable 8-bit 44100 Hz",
                "on  yes no  16-bit | stops: unavailable 16-bit 44100 Hz",
                "on  yes no  float  | stops: unavailable 24-bit 44100 Hz",
                "on  yes no  24-bit | stops: unavailable 24-bit 44100 Hz",
                "on  yes no  32-bit | stops: unavailable 32-bit 44100 Hz",
                "on  yes no  8-bit  | stops: unavailable 8-bit 44100 Hz",
                "on  yes yes 16-bit | stops: unavailable 16-bit 44100 Hz",
                "on  yes yes float  | stops: unavailable 24-bit 44100 Hz",
                "on  yes yes 24-bit | stops: unavailable 24-bit 44100 Hz",
                "on  yes yes 32-bit | stops: unavailable 32-bit 44100 Hz",
                "on  yes yes 8-bit  | stops: unavailable 8-bit 44100 Hz"
            ).map { arrayOf<Any>(it) }
        }
    }

    /** A row ends at the mixer of Android only while the setting is off. */
    class Mixer {
        @Test fun noRowWithTheSettingOnEndsAtTheMixer() = assertEquals(
            emptyList<String>(),
            Provider.rows().map { it[0] as String }.filter { it.startsWith("on") && "mixer" in it }
        )
    }

    /**
     * Every song format against every list of formats of a DAC and both settings: the output opens
     * in the format of the DAC table, or nothing plays, or the song goes through the mixer while
     * the setting is off.
     */
    @RunWith(Parameterized::class)
    class EveryCombination(
        private val dac: DacTable.Dac,
        private val song: DacTable.Song,
        private val setting: Boolean
    ) {
        @Test fun theOutputOpensAsTheDacTableSays() {
            val encoding = if (song.bits == 24) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
            val given = DacTable.expected(dac, song)
            val expected = when {
                !setting -> "mixer ${if (song.bits == 24) "float" else "16-bit"}"
                given == null -> "stops: unavailable ${song.bits}-bit ${song.rate} Hz"
                else -> "bit-perfect ${given.bits}-bit ${given.sampleRate} Hz"
            }
            assertEquals(
                "$dac, $song, setting $setting",
                expected,
                outcome(encoding, song.rate, song.channels, setting, dac.offered)
            )
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0} / {1} / bit-perfect {2}")
            fun rows(): List<Array<Any>> = listOf(false, true).flatMap { setting ->
                DacTable.rows().map { arrayOf<Any>(it[0], it[1], setting) }
            }
        }
    }
}
