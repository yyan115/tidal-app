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
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule of bit-perfect output, over every format of a song and hundreds of generated devices: while the setting is on and a USB DAC plays, a song
 * goes out in a format that holds it unchanged, or nothing goes out and the failure is reported. No case ends at the mixer of Android.
 */
@UnstableApi
class BitPerfectRuleTest {
    private val rates =
        listOf(
            8_000, 22_050, 32_000, 44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800,
            384_000
        )
    private val masks = listOf(4, 12)
    private val dac = Dac(3, "DAC")

    /** How a device answers a request: as it should, with a refusal, by forgetting what it agreed to, or with an output that does not open. */
    private enum class Answer { KEEPS, REFUSES, FORGETS, DOES_NOT_OPEN }

    private data class Song(val rate: Int, val bits: Int, val mask: Int) {
        val encoding get() = if (bits ==
            24
        ) {
            C.ENCODING_PCM_FLOAT
        } else {
            C.ENCODING_PCM_16BIT
        }
    }
    private data class Device(val formats: List<DacFormat>, val answer: Answer)

    private class Port(private val device: Device, private val dac: Dac) : MixerPort {
        private var held: DacFormat? = null
        override fun connected() = listOf(dac)
        override fun playing() = dac
        override fun offered(dac: Dac) = device.formats
        override fun prefer(dac: Dac, format: DacFormat): Boolean {
            if (device.answer !=
                Answer.FORGETS
            ) {
                held = format
            }
            return device.answer != Answer.REFUSES
        }
        override fun preferred(dac: Dac) = held
        override fun clear(dac: Dac) {
            held = null
        }
    }

    private val output = Proxy.newProxyInstance(
        AudioOutput::class.java.classLoader,
        arrayOf(AudioOutput::class.java)
    ) {
            _,
            method,
            _
        ->
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            else -> null
        }
    } as AudioOutput

    /** Plays [song] on [device] and says what is wrong with the result, or null when the rule holds. */
    private fun broken(song: Song, device: Device): String? {
        val tried = mutableListOf<Int>()
        val opened = mutableListOf<OpenedOutput>()
        var reports = 0
        val base = Proxy.newProxyInstance(
            AudioOutputProvider::class.java.classLoader,
            arrayOf(AudioOutputProvider::class.java)
        ) {
                _,
                method,
                arguments
            ->
            when (method.name) {
                "hasPendingReleases" -> false

                "getAudioOutput" -> {
                    tried += (arguments[0] as AudioOutputProvider.OutputConfig).encoding
                    if (device.answer ==
                        Answer.DOES_NOT_OPEN
                    ) {
                        throw AudioOutputProvider.InitializationException()
                    }
                    output
                }

                else -> null
            }
        } as AudioOutputProvider
        val provider =
            BitPerfectOutputProvider(
                base,
                { BitPerfectControl(Port(device, dac)) { true } },
                {
                    opened +=
                        it
                },
                object : BitPerfectOutputProvider.Events {
                    override fun bitPerfectFailed(
                        dac: Dac,
                        format: DacFormat,
                        reason: String,
                        cause: Throwable?
                    ) {
                        reports++
                    }
                    override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
                        if (songBits ==
                            song.bits &&
                            sampleRate == song.rate
                        ) {
                            reports++
                        }
                    }
                }
            )
        val config = AudioOutputProvider.OutputConfig.Builder().setEncoding(
            song.encoding
        ).setSampleRate(song.rate).setChannelMask(song.mask).setBufferSize(19_200).build()
        val stopped = try {
            provider.getAudioOutput(config)
            false
        } catch (
            expected: AudioOutputProvider.InitializationException
        ) {
            true
        }
        if (stopped) {
            return when {
                reports != 1 -> "stopped with $reports reports"
                opened.isNotEmpty() -> "stopped and opened an output"
                else -> null
            }
        }
        val format = opened.singleOrNull()?.bitPerfect ?: return "went through the mixer"
        return when {
            format !in device.formats -> "went out as $format, which the device does not have"

            format.sampleRate != song.rate ||
                format.channelMask != song.mask -> "was changed to $format"

            format.bits < song.bits -> "lost bits in $format"

            reports != 0 -> "plays and was reported as failed"

            else -> null
        }
    }

    private val songs = rates.flatMap { rate ->
        listOf(16, 24).flatMap { bits -> masks.map { Song(rate, bits, it) } }
    }

    private fun devices(count: Int): List<Device> {
        val random = Random(20_261_219)
        val every = rates.flatMap { rate ->
            listOf(16, 24, 32).flatMap { bits -> masks.map { DacFormat(rate, bits, it) } }
        }
        // A device without any format, the one of the reporter, which lacks 44.1 kHz, and generated ones with a few formats up to all of them.
        val named = listOf(
            emptyList(),
            every.filter {
                it.sampleRate >= 48_000 &&
                    it.channelMask == 12
            },
            every
        )
        return (
            named +
                List(count) {
                    every.shuffled(random).take(random.nextInt(0, every.size + 1))
                }
            ).flatMap { formats -> Answer.entries.map { Device(formats, it) } }
    }

    // Fixes: Songs playing through the Android mixer while Bit-perfect USB output is on
    @Test fun everySongIsBitPerfectOrStopsOnEveryDevice() {
        val devices = devices(250)
        val failures = devices.flatMap { device ->
            songs.mapNotNull { song ->
                broken(song, device)?.let {
                    "$song on ${device.formats.size} formats, ${device.answer}: $it"
                }
            }
        }
        assertTrue(
            "${failures.size} of ${devices.size * songs.size} cases break the rule, " +
                "such as ${failures.take(5)}",
            failures.isEmpty()
        )
    }

    @Test fun theCasesHoldBothResults() {
        // The check means something only when many cases play and many stop.
        val playing = devices(250).filter { it.answer == Answer.KEEPS }.sumOf { device ->
            songs.count { song ->
                device.formats.any {
                    it.sampleRate ==
                        song.rate &&
                        it.channelMask == song.mask &&
                        it.bits >= song.bits
                }
            }
        }
        assertTrue("$playing cases play", playing in 2_000..9_000)
        assertEquals(44, songs.size)
    }
}
