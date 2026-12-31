package io.github.yyan115.opentune

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Song files of two channels that a test makes itself, so that it knows every sample of them. The
 * samples of a song are given by their number: the left one of the first frame, the right one of
 * the first frame, and so on.
 */
object SongFiles {
    private const val CHANNELS = 2

    /** A WAV file of whole numbers of [bits], which are the lowest bits of what [sample] says. */
    fun wav(bits: Int, rate: Int, frames: Int, sample: (Int) -> Int): ByteArray =
        wav(1, bits, rate, frames) { data, index ->
            val value = sample(index)
            for (byte in 0 until bits / 8) data.put((value shr (8 * byte)).toByte())
        }

    /** A WAV file of the samples in [data], of the format that has the number [type]. */
    fun wav(type: Int, bits: Int, rate: Int, data: ByteArray): ByteArray =
        wav(type, bits, rate, data.size / (CHANNELS * bits / 8)) { file, index ->
            file.put(data, index * bits / 8, bits / 8)
        }

    /** A WAV file of floating point samples of [bits], which is 32 or 64. */
    fun floatWav(bits: Int, rate: Int, frames: Int, sample: (Int) -> Double): ByteArray =
        wav(3, bits, rate, frames) { data, index ->
            val value = sample(index)
            if (bits == 32) data.putFloat(value.toFloat()) else data.putDouble(value)
        }

    private fun wav(
        type: Int,
        bits: Int,
        rate: Int,
        frames: Int,
        write: (ByteBuffer, Int) -> Unit
    ): ByteArray {
        val frame = CHANNELS * bits / 8
        val size = frames * frame
        val data = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
        data.putShort(type.toShort()).putShort(CHANNELS.toShort()).putInt(rate).putInt(rate * frame)
        data.putShort(frame.toShort()).putShort(bits.toShort())
        data.put("data".toByteArray()).putInt(size)
        for (index in 0 until frames * CHANNELS) write(data, index)
        return data.array()
    }

    /**
     * A FLAC file of whole numbers of [bits], which is 16, 24 or 32. The samples are stored as they
     * are. The last block holds what is left of [frames], as in a real file. A block holds 4,096
     * samples of each channel, or [block] of them. Each block names its rate and its bits, as the
     * blocks of an encoder do, because the decoder of Android forgets STREAMINFO when a song goes
     * on after a seek or runs into one of the same format. Only 32 bits are left to STREAMINFO,
     * because the decoder of an older Android does not know their name.
     */
    fun flac(bits: Int, rate: Int, frames: Int, sample: (Int) -> Int): ByteArray {
        val name = checkNotNull(FLAC_BITS[bits]) { "The writer knows no $bits bits" }
        return flac(bits, rate, frames, name, sample)
    }

    /** The same file with [bitsCode] as the name of the bits, which is 7 for 32 bits. */
    fun flac(
        bits: Int,
        rate: Int,
        frames: Int,
        bitsCode: Int,
        sample: (Int) -> Int,
        block: Int = BLOCK
    ): ByteArray {
        val blocks = (frames + block - 1) / block
        require(blocks <= 0x10000) { "$frames frames are more than the writer can count" }
        val rateCode = checkNotNull(FLAC_RATES[rate]) { "FLAC has no short name for $rate Hz" }
        val width = bits / 8
        val last = frames - (blocks - 1) * block
        fun size(number: Int, length: Int) = 5 + coded(number).size +
            (if (length == BLOCK) 0 else 2) + CHANNELS * (1 + length * width) + 2
        val sizes = List(blocks) { size(it, if (it < blocks - 1) block else last) }
        val whole = sizes.sum()
        val data = ByteBuffer.allocate(42 + whole).order(ByteOrder.BIG_ENDIAN)
        // The block STREAMINFO, which is the last block before the audio: the least and the most
        // samples and bytes of a block, the sample rate, the channels, the bits and the number of
        // samples, and a checksum of the samples, which is not given.
        data.put("fLaC".toByteArray()).put(0x80.toByte()).put(0).putShort(34)
        data.putShort(block.toShort()).putShort(block.toShort())
        for (size in listOf(sizes.min(), sizes.max())) {
            data.put((size shr 16).toByte()).putShort(size.toShort())
        }
        data.putLong(
            (rate.toLong() shl 44) or ((CHANNELS - 1L) shl 41) or ((bits - 1L) shl 36) or
                frames.toLong()
        )
        data.put(ByteArray(16))
        for (number in 0 until blocks) {
            val start = data.position()
            val length = if (number < blocks - 1) block else last
            // The start of a frame, 4,096 samples or the number that follows below, the rate, two
            // channels, the bits, and the number of the frame.
            data.put(0xFF.toByte()).put(0xF8.toByte())
            data.put(((if (length == BLOCK) 0xC0 else 0x70) or rateCode).toByte())
            data.put((0x10 or (bitsCode shl 1)).toByte())
            data.put(coded(number))
            if (length != BLOCK) data.putShort((length - 1).toShort())
            data.put(checksum(data.array(), start, data.position(), 8, 0x07).toByte())
            for (channel in 0 until CHANNELS) {
                // Samples that are stored as they are.
                data.put(0x02)
                for (frame in 0 until length) {
                    val value = sample((number * block + frame) * CHANNELS + channel)
                    for (byte in width - 1 downTo 0) data.put((value shr (8 * byte)).toByte())
                }
            }
            data.putShort(checksum(data.array(), start, data.position(), 16, 0x8005).toShort())
        }
        return data.array()
    }

    /** The number of a frame as FLAC writes it, in the way of UTF-8. */
    private fun coded(number: Int): ByteArray = when {
        number < 0x80 -> byteArrayOf(number.toByte())

        number < 0x800 ->
            byteArrayOf((0xC0 or (number shr 6)).toByte(), (0x80 or (number and 63)).toByte())

        else -> byteArrayOf(
            (0xE0 or (number shr 12)).toByte(),
            (0x80 or (number shr 6 and 63)).toByte(),
            (0x80 or (number and 63)).toByte()
        )
    }

    private fun checksum(data: ByteArray, from: Int, to: Int, bits: Int, polynomial: Int): Int {
        var sum = 0
        for (index in from until to) {
            sum = sum xor ((data[index].toInt() and 0xFF) shl (bits - 8))
            repeat(8) {
                val high = sum shr (bits - 1) and 1
                sum = (sum shl 1) and ((1 shl bits) - 1)
                if (high == 1) sum = sum xor polynomial
            }
        }
        return sum
    }

    private const val BLOCK = 4_096

    /** The codes of the rates and of the bits in the header of a FLAC frame. */
    private val FLAC_RATES = mapOf(
        88_200 to 1,
        176_400 to 2,
        192_000 to 3,
        44_100 to 9,
        48_000 to 10,
        96_000 to 11
    )
    private val FLAC_BITS = mapOf(16 to 4, 24 to 6, 32 to 0)
}
