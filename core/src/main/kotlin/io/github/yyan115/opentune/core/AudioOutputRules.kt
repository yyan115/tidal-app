package io.github.yyan115.opentune.core

import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A format that a USB DAC takes unchanged: whole numbers of [bits] at [sampleRate], in the channels of [channelMask]. */
data class DacFormat(val sampleRate: Int, val bits: Int, val channelMask: Int)

/** A sample rate in kilohertz as it is written, such as 44.1 or 96. */
fun kilohertz(rate: Int): String =
    java.math.BigDecimal(rate).movePointLeft(3).stripTrailingZeros().toPlainString()

/** A depth and a sample rate as the app writes them, such as "24-bit 96 kHz". */
fun formatLabel(bits: Int, sampleRate: Int): String = "$bits-bit ${kilohertz(sampleRate)} kHz"

/** The label of [format], such as "16-bit 44.1 kHz". */
fun DacFormat.label(): String = formatLabel(bits, sampleRate)

/** Which format of a DAC carries a song without a change. */
object DacChoice {
    /**
     * The format to ask for, or null when the DAC offers none that holds every one of the [songBits] of a song at its own sample rate and in its
     * own channels. A wider format holds a narrower song exactly, and the narrowest one that does is taken.
     */
    fun choose(
        offered: List<DacFormat>,
        sampleRate: Int,
        channelMask: Int,
        songBits: Int
    ): DacFormat? = offered.filter {
        it.sampleRate == sampleRate && it.channelMask == channelMask &&
            it.bits >= songBits
    }.minByOrNull { it.bits }
}

/**
 * Writes samples as whole numbers of a larger size without losing a bit. A float sample holds a 24-bit sample exactly, and a 16-bit sample moves
 * into the top of a wider number. Samples are read and written in the byte order of the buffers.
 */
object PcmConversion {
    /** Reads [samples] float samples of [source] and writes them to [target] as whole numbers of [bits], which is 24 (three bytes) or 32. */
    fun floatToInteger(source: ByteBuffer, target: ByteBuffer, samples: Int, bits: Int) {
        repeat(samples) {
            val sample = source.float
            if (bits ==
                24
            ) {
                putThreeBytes(
                    target,
                    (sample * 8_388_608f).roundToInt().coerceIn(-8_388_608, 8_388_607)
                )
            } else {
                target.putInt(
                    (sample.toDouble() * 2_147_483_648.0).roundToLong().coerceIn(
                        Int.MIN_VALUE.toLong(),
                        Int.MAX_VALUE.toLong()
                    ).toInt()
                )
            }
        }
    }

    /** Reads [samples] 16-bit samples of [source] and writes them to [target] as whole numbers of [bits], which is 24 (three bytes) or 32. */
    fun shortToInteger(source: ByteBuffer, target: ByteBuffer, samples: Int, bits: Int) {
        repeat(samples) {
            val sample = source.short.toInt()
            if (bits == 24) putThreeBytes(target, sample shl 8) else target.putInt(sample shl 16)
        }
    }

    private fun putThreeBytes(target: ByteBuffer, value: Int) {
        if (target.order() ==
            java.nio.ByteOrder.LITTLE_ENDIAN
        ) {
            target.put(value.toByte())
            target.put((value shr 8).toByte())
            target.put(
                (
                    value shr
                        16
                    ).toByte()
            )
        } else {
            target.put((value shr 16).toByte())
            target.put((value shr 8).toByte())
            target.put(value.toByte())
        }
    }
}

/**
 * Notices a player that says it plays while its position stays. Only a step of [stepUs] or more from the last position that counted, forward or
 * back, is progress: an output that has stopped can report positions that wander by a fraction of a second.
 */
class StallDetector(private val limitMs: Long = 5_000, private val stepUs: Long = 1_000_000) {
    private var position: Long? = null
    private var movedAt = 0L

    @Synchronized fun moved(positionUs: Long, now: Long) {
        val last = position
        if (last == null ||
            kotlin.math.abs(positionUs - last) >= stepUs
        ) {
            position = positionUs
            movedAt = now
        }
    }

    /** Whether the output has stood still too long. While the player does not play, nothing is expected to move and the wait starts over. */
    @Synchronized fun stalled(playing: Boolean, now: Long): Boolean {
        if (!playing) {
            movedAt = now
            return false
        }
        return now - movedAt >= limitMs
    }

    @Synchronized fun reset(now: Long) {
        position = null
        movedAt = now
    }
}

/** What to do about an output that stopped. A song gets one new output. When that one stops as well, playback stops and the listener is told. */
class StallPolicy {
    enum class Action { RESTART, GIVE_UP }
    private var restarted: String? = null

    fun stalled(song: String): Action = if (song ==
        restarted
    ) {
        Action.GIVE_UP
    } else {
        restarted = song
        Action.RESTART
    }

    /** The player moved to another song, which has its new output still to come. */
    fun songChanged() {
        restarted = null
    }
}
