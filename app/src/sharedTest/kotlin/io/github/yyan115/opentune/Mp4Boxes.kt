package io.github.yyan115.opentune

import java.nio.ByteBuffer

/** The boxes that an MP4 file is made of. A box is its length, its name of four signs, its body. */
object Mp4Boxes {
    const val HEADER = 8
    private const val MOVIE_TIMESCALE = 1000
    private const val NORMAL_SPEED = 0x00010000
    private const val VOLUME = 0x0100
    private const val LANGUAGE = 0x55C4
    private const val TRACK_ENABLED_IN_MOVIE = 3
    private val matrix = ints(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000)

    fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()

    fun shorts(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 2).apply {
        values.forEach { putShort(it.toShort()) }
    }.array()

    fun box(type: String, vararg parts: ByteArray): ByteArray {
        val size = HEADER + parts.sumOf { it.size }
        val whole = ByteBuffer.allocate(size).putInt(size).put(type.toByteArray(Charsets.US_ASCII))
        parts.forEach(whole::put)
        return whole.array()
    }

    fun full(type: String, flags: Int, body: ByteArray, version: Int = 0): ByteArray =
        box(type, ints((version shl 24) or flags), body)

    /**
     * The description of audio. The rate has 16 bits here, so a higher one is written as 0 and
     * stands in the configuration of the codec.
     */
    fun soundEntry(
        type: String,
        channels: Int,
        bits: Int,
        rate: Int,
        vararg config: ByteArray
    ): ByteArray = box(
        type,
        ByteArray(6) + shorts(1) + ByteArray(8) + shorts(channels, bits, 0, 0),
        ints(if (rate <= 0xFFFF) rate shl 16 else 0),
        *config
    )

    /**
     * The box that describes a song of [frames] samples: one track of sound whose samples are what
     * [entry] says and lie where [table] says. [extra] follows the track.
     */
    fun movie(
        entry: ByteArray,
        rate: Int,
        frames: Int,
        table: List<ByteArray>,
        extra: ByteArray = ByteArray(0)
    ): ByteArray {
        val length = (frames.toLong() * MOVIE_TIMESCALE / rate).toInt()
        val sound = "soun".toByteArray() + ByteArray(12) + "Sound".toByteArray() + ByteArray(1)
        val here = full("url ", 1, ByteArray(0))
        val description = full("stsd", 0, ints(1) + entry)
        val media = box(
            "mdia",
            full("mdhd", 0, ints(0, 0, rate, frames) + shorts(LANGUAGE, 0)),
            full("hdlr", 0, ints(0) + sound),
            box(
                "minf",
                full("smhd", 0, shorts(0, 0)),
                box("dinf", full("dref", 0, ints(1) + here)),
                box("stbl", description, *table.toTypedArray())
            )
        )
        val shown = ByteArray(8) + shorts(0, 0, VOLUME, 0) + matrix + ints(0, 0)
        val track = full("tkhd", TRACK_ENABLED_IN_MOVIE, ints(0, 0, 1, 0, length) + shown)
        val header = ints(0, 0, MOVIE_TIMESCALE, length, NORMAL_SPEED) + shorts(VOLUME, 0) +
            ByteArray(8) + matrix + ByteArray(24) + ints(2)
        return box("moov", full("mvhd", 0, header), box("trak", track, media), extra)
    }
}
