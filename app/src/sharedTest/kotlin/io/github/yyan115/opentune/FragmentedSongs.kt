package io.github.yyan115.opentune

import java.nio.ByteBuffer

/**
 * Songs in AAC as fragmented MP4, which ffmpeg made of two sweeps of nine seconds: AAC-LC, as TIDAL
 * sends it in high quality, and HE-AAC, as it sends it in low quality. Their segments are boxes
 * moof and mdat only, as the ones of TIDAL, so the file of one is what a download of version 0.8.5
 * wrote.
 */
object FragmentedSongs {
    const val LOW = "aac-he.m4a"
    const val HIGH = "aac-lc.m4a"
    val both = listOf(LOW, HIGH)

    /** The length of each song. */
    const val MILLIS = 9_000L

    fun bytes(name: String): ByteArray = checkNotNull(
        javaClass.classLoader?.getResourceAsStream("seek/$name")
    ) { "No song $name" }.use { it.readBytes() }

    /** The boxes of [file], each with its first byte. */
    fun boxes(file: ByteArray): List<Pair<String, Int>> = buildList {
        var at = 0
        while (at + Mp4Boxes.HEADER <= file.size) {
            val size = ByteBuffer.wrap(file, at, 4).getInt()
            add(String(file, at + 4, 4, Charsets.US_ASCII) to at)
            check(size >= Mp4Boxes.HEADER) { "A box without a size at $at" }
            at += size
        }
    }

    /** [file] without the tags of its song, the box udta at the end of its box moov. */
    fun untagged(file: ByteArray): ByteArray {
        val boxes = boxes(file)
        val at = boxes.indexOfFirst { it.first == "moov" }
        val (from, to) = boxes[at].second to boxes[at + 1].second
        var inside = from + Mp4Boxes.HEADER
        while (inside < to && String(file, inside + 4, 4, Charsets.US_ASCII) != "udta") {
            inside += ByteBuffer.wrap(file, inside, 4).getInt()
        }
        if (inside >= to) return file
        val out = file.copyOfRange(0, inside) + file.copyOfRange(to, file.size)
        ByteBuffer.wrap(out, from, 4).putInt(inside - from)
        return out
    }

    /** The initialization segment of [file] and its segments, as the files of a stream. */
    fun parts(file: ByteArray): List<ByteArray> {
        val starts = boxes(file).filter { it.first == "moof" }.map { it.second }
        val cuts = listOf(0) + starts + file.size
        return cuts.zipWithNext { from, to -> file.copyOfRange(from, to) }
    }
}
