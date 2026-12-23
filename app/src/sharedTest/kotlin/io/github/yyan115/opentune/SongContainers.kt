package io.github.yyan115.opentune

import io.github.yyan115.opentune.Mp4Boxes.box
import io.github.yyan115.opentune.Mp4Boxes.full
import io.github.yyan115.opentune.Mp4Boxes.ints
import io.github.yyan115.opentune.Mp4Boxes.shorts
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** How a file stores samples as they are. */
class Pcm(
    val bits: Int,
    val floating: Boolean = false,
    val big: Boolean = false,
    val signed: Boolean = bits > 8
) {
    private val order = if (big) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN

    /** The samples whose values, between -1 and 1, [sample] gives by their number. */
    fun bytes(count: Int, sample: (Int) -> Double): ByteArray {
        val data = ByteBuffer.allocate(count * bits / 8).order(order)
        for (index in 0 until count) {
            val value = sample(index)
            when {
                floating && bits == 32 -> data.putFloat(value.toFloat())
                floating -> data.putDouble(value)
                else -> put(data, (value * (1L shl (bits - 1))).roundToLong())
            }
        }
        return data.array()
    }

    private fun put(data: ByteBuffer, value: Long) {
        val stored = if (signed) value else value + (1L shl (bits - 1))
        val shifts = 0 until bits step 8
        for (shift in if (big) shifts.reversed() else shifts) data.put((stored shr shift).toByte())
    }

    override fun toString() = (if (signed || floating) "" else "unsigned ") + "$bits-bit" +
        (if (floating) " float" else "") + if (big) ", big-endian" else ""
}

/**
 * The audio of a song of two channels, in the packets that a container stores. A packet holds
 * [samples] samples of each channel, and the last one holds the rest of [frames].
 */
class Packets(val data: List<ByteArray>, val samples: Int, val frames: Int)

/**
 * Song files in the containers that hold more than one kind of audio, made of packets. Every file
 * holds one song of two channels.
 */
object SongContainers {
    private const val CHANNELS = 2

    /** Packets of a tenth of a second of the samples of [pcm]. */
    fun samples(pcm: Pcm, rate: Int, frames: Int, sample: (Int) -> Double): Packets {
        val bytes = pcm.bytes(frames * CHANNELS, sample)
        val each = rate / 10
        val size = each * CHANNELS * pcm.bits / 8
        val packets = bytes.indices.step(size).map {
            bytes.copyOfRange(it, minOf(it + size, bytes.size))
        }
        return Packets(packets, each, frames)
    }

    /** The packets of a FLAC file, and the block that describes them. */
    fun flac(file: ByteArray): Pair<ByteArray, Packets> {
        val song = FlacStream(file)
        val packets = song.frames.map { file.copyOfRange(it.offset, it.offset + it.size) }
        val info = byteArrayOf(0x80.toByte()) + file.copyOfRange(5, 42)
        return info to Packets(packets, song.frames[0].samples, song.totalSamples.toInt())
    }

    /** ALAC packets of samples that are stored as they are, and the block that describes them. */
    fun alac(bits: Int, rate: Int, frames: Int, sample: (Int) -> Double): Pair<ByteArray, Packets> {
        val block = 4_096
        val packets = (0 until frames step block).map { start ->
            val length = minOf(block, frames - start)
            val whole = length == block
            val data = Bits(8 + length * CHANNELS * bits / 8)
            // An element of two channels, whose length follows when it is not the usual one, and
            // whose samples are not compressed.
            data.put(1, 3).put(0, 16).put(if (whole) 0 else 1, 1).put(0, 2).put(1, 1)
            if (!whole) data.put(length.toLong(), 32)
            for (index in 0 until length * CHANNELS) {
                val value = sample(start * CHANNELS + index)
                data.put((value * (1L shl (bits - 1))).roundToLong(), bits)
            }
            data.put(7, 3).bytes()
        }
        val config = ints(block) + byteArrayOf(0, bits.toByte(), 40, 10, 14, CHANNELS.toByte()) +
            shorts(255) + ints(0, 0, rate)
        return config to Packets(packets, block, frames)
    }

    /**
     * An MP4 file with the index at its end, as most programs write it. The files of QuickTime have
     * the [brand] "qt  ". Samples that are stored as they are have a [frameSize], because the index
     * counts each of them.
     */
    fun mp4(
        brand: String,
        entry: ByteArray,
        rate: Int,
        song: Packets,
        frameSize: Int = 0
    ): ByteArray {
        val count = song.data.size
        val rest = song.frames - (count - 1) * song.samples
        val (times, inChunk, sizes) = if (frameSize > 0) {
            Triple(ints(1, song.frames, 1), song.frames, ints(frameSize, song.frames))
        } else {
            val each = ints(*IntArray(count) { song.data[it].size })
            val lengths = if (count == 1) {
                ints(1, 1, rest)
            } else {
                ints(2, count - 1, song.samples, 1, rest)
            }
            Triple(lengths, count, ints(0, count) + each)
        }
        val start = box("ftyp", brand.toByteArray() + ints(0) + brand.toByteArray())
        val table = listOf(
            full("stts", 0, times),
            full("stsc", 0, ints(1, 1, inChunk, 1)),
            full("stsz", 0, sizes),
            full("stco", 0, ints(1, start.size + Mp4Boxes.HEADER))
        )
        return start + box("mdat", *song.data.toTypedArray()) +
            Mp4Boxes.movie(entry, rate, song.frames, table)
    }

    /**
     * The description of samples in a file of QuickTime. Its first form knows at most 16 bits. The
     * second one adds how many bytes a packet has, and says in a box of its own which end of a
     * sample comes first.
     */
    fun quickTimeEntry(type: String, pcm: Pcm, rate: Int): ByteArray {
        if (pcm.bits <= 16) return Mp4Boxes.soundEntry(type, CHANNELS, pcm.bits, rate)
        val size = pcm.bits / 8
        val order = box("enda", shorts(if (pcm.big) 0 else 1))
        val wave = box("wave", box("frma", type.toByteArray()), order, ints(8, 0))
        return box(
            type,
            ByteArray(6) + shorts(1, 1, 0, 0, 0) + shorts(CHANNELS, 16, 0, 0) + ints(rate shl 16),
            ints(1, size, size * CHANNELS, 2),
            wave
        )
    }

    /** The third form of the description, which names the samples by numbers and has every rate. */
    fun quickTimeLongEntry(pcm: Pcm, rate: Int): ByteArray {
        val flags = (if (pcm.floating) 1 else 0) or (if (pcm.big) 2 else 0) or
            (if (pcm.signed && !pcm.floating) 4 else 0) or 8
        return box(
            "lpcm",
            ByteArray(6) + shorts(1, 2, 0, 0, 0) + shorts(3, 16, -2, 0) + ints(0x00010000, 72),
            ByteBuffer.allocate(8).putDouble(rate.toDouble()).array(),
            ints(CHANNELS, 0x7F000000, pcm.bits, flags, pcm.bits / 8 * CHANNELS, 1)
        )
    }

    /** The description of samples in a file of MP4 itself. */
    fun mp4Entry(pcm: Pcm, rate: Int): ByteArray {
        val config = full("pcmC", 0, byteArrayOf(if (pcm.big) 0 else 1, pcm.bits.toByte()))
        val type = if (pcm.floating) "fpcm" else "ipcm"
        return Mp4Boxes.soundEntry(type, CHANNELS, pcm.bits, rate, config)
    }

    /** A Matroska file. [codec] is the name that Matroska has for the kind of audio. */
    fun mka(
        codec: String,
        bits: Int,
        rate: Int,
        song: Packets,
        config: ByteArray? = null
    ): ByteArray {
        val seconds = song.frames.toDouble() / rate
        val length = ByteBuffer.allocate(8).putDouble(seconds * 1_000).array()
        val frequency = ByteBuffer.allocate(8).putDouble(rate.toDouble()).array()
        val audio = element(0xB5, frequency) + element(0x9F, CHANNELS) + element(0x6264, bits)
        val track = element(0xD7, 1) + element(0x73C5, 1) + element(0x83, 2) +
            element(0x86, codec.toByteArray()) +
            (config?.let { element(0x63A2, it) } ?: ByteArray(0)) + element(0xE1, audio)
        val blocks = song.data.mapIndexed { index, packet ->
            val at = (index.toLong() * song.samples * 1_000 / rate).toInt()
            element(0xA3, byteArrayOf(0x81.toByte()) + shorts(at) + byteArrayOf(0), packet)
        }
        val head = element(0x4286, 1) + element(0x42F7, 1) + element(0x42F2, 4) +
            element(0x42F3, 8) + element(0x4282, "matroska".toByteArray()) +
            element(0x4287, 4) + element(0x4285, 2)
        return element(0x1A45DFA3, head) + element(
            0x18538067,
            element(0x1549A966, element(0x2AD7B1, 1_000_000), element(0x4489, length)),
            element(0x1654AE6B, element(0xAE, track)),
            element(0x1F43B675, element(0xE7, 0), *blocks.toTypedArray())
        )
    }

    /**
     * An OGG file of FLAC. [info] is the block that describes the stream. A page of OGG holds one
     * packet here, and counts the samples up to its end.
     */
    fun oggFlac(info: ByteArray, song: Packets): ByteArray {
        // Two packets come before the audio: the block with the number of packets that follow it
        // before the audio, and the last block, an empty list of names.
        val block = info.copyOf().also { it[0] = 0 }
        val first = byteArrayOf(0x7F) + "FLAC".toByteArray() + byteArrayOf(1, 0, 0, 1) +
            "fLaC".toByteArray() + block
        val names = byteArrayOf(0x84.toByte(), 0, 0, 8) + ByteArray(8)
        val packets = listOf(first, names) + song.data
        return packets.foldIndexed(ByteArray(0)) { index, all, packet ->
            val samples = if (index < 2) 0 else minOf((index - 1) * song.samples, song.frames)
            val kind = if (index == 0) {
                2
            } else if (index == packets.lastIndex) {
                4
            } else {
                0
            }
            all + oggPage(kind, samples, index, packet)
        }
    }

    private fun oggPage(kind: Int, samples: Int, number: Int, packet: ByteArray): ByteArray {
        // The length of the packet as numbers of up to 255, the last of which is smaller.
        val lengths = ByteArray(packet.size / 255 + 1) { 0xFF.toByte() }
        lengths[lengths.lastIndex] = (packet.size % 255).toByte()
        val page = ByteBuffer.allocate(27 + lengths.size + packet.size)
            .order(ByteOrder.LITTLE_ENDIAN).put("OggS".toByteArray()).put(0).put(kind.toByte())
            .putLong(samples.toLong()).putInt(1).putInt(number).putInt(0)
            .put(lengths.size.toByte()).put(lengths).put(packet)
        var sum = 0
        for (byte in page.array()) {
            sum = sum xor (byte.toInt() shl 24)
            repeat(8) { sum = if (sum < 0) (sum shl 1) xor 0x04C11DB7 else sum shl 1 }
        }
        return page.putInt(22, sum).array()
    }

    private fun element(id: Int, value: Int) = element(id, ints(value))

    private fun element(id: Int, vararg parts: ByteArray): ByteArray {
        val name = ints(id).dropWhile { it == 0.toByte() }.toByteArray()
        val size = parts.sumOf { it.size }
        // The first bit that is set tells how many bytes the length has, which is always four here.
        val whole = ByteBuffer.allocate(name.size + 4 + size).put(name).putInt(size or 0x10000000)
        parts.forEach(whole::put)
        return whole.array()
    }

    /** Numbers of any count of bits, one behind the other. */
    private class Bits(size: Int) {
        private val data = ByteArray(size)
        private var used = 0

        @IgnorableReturnValue
        fun put(value: Long, count: Int) = apply {
            for (bit in count - 1 downTo 0) {
                if (value shr bit and 1 == 1L) {
                    val at = used / 8
                    data[at] = (data[at].toInt() or (0x80 shr used % 8)).toByte()
                }
                used++
            }
        }

        fun bytes() = data.copyOf((used + 7) / 8)
    }
}
