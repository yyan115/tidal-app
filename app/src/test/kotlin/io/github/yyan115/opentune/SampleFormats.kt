package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** A format in which the player library stores the samples of a stream, such as PCM_24BIT. */
@UnstableApi
class SampleFormat(
    private val name: String,
    val encoding: Int,
    val bits: Int,
    val floating: Boolean,
    private val order: ByteOrder
) {
    private val scale = (1L shl (bits - 1)).toDouble()

    /** [value], which is between -1 and 1, as a sample of this format holds it. */
    fun stored(value: Double): Double = when {
        floating && bits == 32 -> value.toFloat().toDouble()
        floating -> value
        else -> whole(value) / scale
    }

    private fun whole(value: Double) = (value * scale).roundToLong()

    /** [frames] as the audio of two channels that hold the same samples. */
    fun audio(frames: List<Double>): ByteBuffer {
        val data = ByteBuffer.allocateDirect(frames.size * 2 * bits / 8).order(order)
        for (frame in frames) repeat(2) { put(data, frame) }
        data.flip()
        return data.order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun put(data: ByteBuffer, value: Double) {
        if (floating) {
            if (bits == 32) data.putFloat(value.toFloat()) else data.putDouble(value)
            return
        }
        // Samples of 8 bits have no sign, and their silence is the middle value.
        val sample = whole(value) + if (bits == 8) 128 else 0
        val shifts = (0 until bits step 8).toList()
        for (shift in if (order == ByteOrder.LITTLE_ENDIAN) shifts else shifts.reversed()) {
            data.put((sample shr shift).toByte())
        }
    }

    /** The format of a stream of two channels at [rate] whose samples are stored this way. */
    fun stream(rate: Int): Format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(encoding).setChannelCount(2).setSampleRate(rate).build()

    override fun toString() = name
}

/**
 * Every PCM format of the player library. The formats are read from its class, so that a format
 * that a later version adds is found, and the size of a sample is written down here, so that the
 * app is not compared with the functions of the library that it uses.
 */
@UnstableApi
object SampleFormats {
    private const val PREFIX = "ENCODING_PCM_"
    private const val WHOLE = false
    private const val FLOATING = true

    private val known = mapOf(
        "8BIT" to (8 to WHOLE),
        "16BIT" to (16 to WHOLE),
        "16BIT_BIG_ENDIAN" to (16 to WHOLE),
        "24BIT" to (24 to WHOLE),
        "24BIT_BIG_ENDIAN" to (24 to WHOLE),
        "32BIT" to (32 to WHOLE),
        "32BIT_BIG_ENDIAN" to (32 to WHOLE),
        "FLOAT" to (32 to FLOATING),
        "FLOAT_BIG_ENDIAN" to (32 to FLOATING),
        "DOUBLE" to (64 to FLOATING),
        "DOUBLE_BIG_ENDIAN" to (64 to FLOATING)
    )

    /** Every encoding of the player library by its name, compressed ones as well. */
    fun encodings(): Map<String, Int> = C::class.java.fields
        .filter { it.name.startsWith("ENCODING_") }.associate { it.name to it.getInt(null) }

    fun all(): List<SampleFormat> = encodings().filterKeys { it.startsWith(PREFIX) }.map {
        val name = it.key.removePrefix(PREFIX)
        val (bits, floating) = known[name] ?: throw AssertionError(
            "The player library has the PCM format ${it.key}, which the app was not checked " +
                "with. Add it to SampleFormats, and SampleFormatRulesTest shows what misses it."
        )
        val big = name.endsWith("BIG_ENDIAN")
        val order = if (big) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        SampleFormat("PCM_$name", it.value, bits, floating, order)
    }
}
