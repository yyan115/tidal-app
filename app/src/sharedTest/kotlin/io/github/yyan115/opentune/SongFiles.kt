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
     * A FLAC file of 32-bit samples that are stored as they are. The number of frames is rounded up
     * to a whole block, and a block is counted in one byte, so the file has 127 blocks at most.
     */
    fun flac32(rate: Int, frames: Int, sample: (Int) -> Int): ByteArray {
        val blocks = (frames + BLOCK - 1) / BLOCK
        require(blocks <= 127) { "$frames frames are more than the writer can count" }
        val size = 6 + CHANNELS * (1 + BLOCK * 4) + 2
        val data = ByteBuffer.allocate(42 + blocks * size).order(ByteOrder.BIG_ENDIAN)
        // The block STREAMINFO, which is the last block before the audio: the least and the most
        // samples and bytes of a block, the sample rate, the channels, the bits and the number of
        // samples, and a checksum of the samples, which is not given.
        data.put("fLaC".toByteArray()).put(0x80.toByte()).put(0).putShort(34)
        data.putShort(BLOCK.toShort()).putShort(BLOCK.toShort())
        repeat(2) { data.put((size shr 16).toByte()).putShort(size.toShort()) }
        data.putLong(
            (rate.toLong() shl 44) or ((CHANNELS - 1L) shl 41) or (31L shl 36) or
                (blocks.toLong() * BLOCK)
        )
        data.put(ByteArray(16))
        for (block in 0 until blocks) {
            val start = data.position()
            // The start of a frame, 4,096 samples at the rate of STREAMINFO, two channels with the
            // bits of STREAMINFO, and the number of the frame.
            data.put(0xFF.toByte()).put(0xF8.toByte()).put(0xC0.toByte()).put(0x10)
            data.put(block.toByte())
            data.put(checksum(data.array(), start, data.position(), 8, 0x07).toByte())
            for (channel in 0 until CHANNELS) {
                // Samples that are stored as they are.
                data.put(0x02)
                for (frame in 0 until BLOCK) {
                    data.putInt(sample((block * BLOCK + frame) * CHANNELS + channel))
                }
            }
            data.putShort(checksum(data.array(), start, data.position(), 16, 0x8005).toShort())
        }
        return data.array()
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
}
