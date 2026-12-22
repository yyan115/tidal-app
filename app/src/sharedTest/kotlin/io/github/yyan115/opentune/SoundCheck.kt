package io.github.yyan115.opentune

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * A song of two channels whose samples a test knows. [sample] gives each of them by its number, the
 * left one of the first frame, the right one of the first frame, and so on, as a whole number of
 * [bits].
 */
class KnownSong(
    val title: String,
    val bits: Int,
    val rate: Int,
    val frames: Int,
    val sample: (Int) -> Int
) {
    val samples get() = frames * 2

    /** What is left of the song from [frame] on. */
    fun from(frame: Int) =
        KnownSong("$title from frame $frame", bits, rate, frames - frame) { sample(it + frame * 2) }

    companion object {
        /**
         * A song that a test makes up. Its samples use the whole range and every bit, and each one
         * is far from the one before it, so a sample that was faded, moved, cut or left out shows.
         * The smallest and the largest values are the last samples, so that the end of the song is
         * no silence.
         */
        fun madeUp(title: String, bits: Int, rate: Int, frames: Int, seed: Int): KnownSong {
            val span = 1L shl bits
            val top = (span / 2 - 1).toInt()
            val end = listOf(1, -1, top, -top - 1)
            val step = if (bits == 16) 7_919L else 5_000_011L
            return KnownSong(title, bits, rate, frames) { index ->
                end.getOrNull(index - (frames * 2 - end.size))
                    ?: (((index * step + seed) and (span - 1)) - span / 2).toInt()
            }
        }
    }
}

/** What one output of Android took: its bytes, the encoding of its samples and their rate. */
class TakenSound(bytes: ByteArray, private val encoding: Int, val rate: Int) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val width = when (encoding) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> throw IllegalArgumentException("The samples have the encoding $encoding")
    }
    val samples = bytes.size / width

    /** The bytes after the last whole sample. */
    val rest = bytes.size % width

    /** A sample as a number of 32 bits. Every encoding fits into it without rounding. */
    fun sample(index: Int): Double {
        data.position(index * width)
        return when (encoding) {
            C.ENCODING_PCM_16BIT -> data.getShort() * 65_536.0
            C.ENCODING_PCM_24BIT -> SoundCheck.int24(data) * 256.0
            C.ENCODING_PCM_32BIT -> data.getInt().toDouble()
            else -> data.getFloat() * 2_147_483_648.0
        }
    }
}

/** Compares what an output of Android took with the songs that played on it, sample by sample. */
object SoundCheck {
    /** What the first 20 ms of a new output hold. */
    enum class Start {
        /** Silence, and the song begins after it. */
        SILENCE,

        /** The song, which gets louder from nothing. */
        FADE
    }

    /**
     * Says where [taken] first differs from [songs], which play one after another with nothing
     * between them, or null when every sample is there and is right.
     */
    fun difference(taken: TakenSound, songs: List<KnownSong>, start: Start): String? {
        val first = taken.rate / 50 * 2
        var at = 0
        if (start == Start.SILENCE) {
            while (at < first) {
                val got = if (at < taken.samples) taken.sample(at) else 0.0
                if (got != 0.0) return "The first 20 ms are no silence. Sample $at is $got."
                at++
            }
        }
        for (song in songs) {
            if (song.rate != taken.rate) {
                return "${song.title} has ${song.rate} Hz, and the output runs at ${taken.rate} Hz."
            }
            val scale = (1L shl (32 - song.bits)).toDouble()
            for (index in 0 until song.samples) {
                if (at >= taken.samples) return missing(song, index)
                val wanted = song.sample(index) * scale
                val got = taken.sample(at)
                // A faded sample lies between nothing and the sample of the song.
                val right = if (start == Start.FADE && at < first) {
                    got * wanted >= 0 && abs(got) <= abs(wanted)
                } else {
                    got == wanted
                }
                if (!right) return wrong(song, index, got / scale)
                at++
            }
        }
        val more = taken.samples - at
        if (more > 0) return "$more samples follow the end of ${songs.last().title}."
        return if (taken.rest > 0) "${taken.rest} bytes follow the last sample." else null
    }

    private fun place(song: KnownSong, index: Int): String {
        val side = if (index % 2 == 0) "left" else "right"
        val ms = index / 2 * 1_000L / song.rate
        return "sample $index of ${song.samples} of ${song.title} ($side, at $ms ms)"
    }

    private fun wrong(song: KnownSong, index: Int, got: Double): String {
        // A part of a step shows as it is, such as a sample that was cut to fewer bits.
        val number = if (got % 1 == 0.0) got.toLong().toString() else got.toString()
        return "The first wrong one is ${place(song, index)}. " +
            "It is ${song.sample(index)} in the song, and Android got $number."
    }

    private fun missing(song: KnownSong, index: Int) =
        "The sound ends too early. The first missing one is ${place(song, index)}."

    /** Reads a whole number of three bytes, the lowest first. */
    fun int24(data: ByteBuffer): Int {
        val low = data.get().toInt() and 0xFF
        val middle = data.get().toInt() and 0xFF
        return low or (middle shl 8) or (data.get().toInt() shl 16)
    }
}
