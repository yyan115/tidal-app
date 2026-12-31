package io.github.yyan115.opentune.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * The tags of a song in an MP4 file, as other music players read them: the box udta in the box
 * moov, with the list ilst that iTunes brought in. A download in AAC is such a file, and TIDAL
 * sends its segments without a word about the song.
 *
 * Only the initialization segment of a fragmented file is changed. Its sound lies in the segments
 * behind it, whose places are counted from their own start, so a longer description moves nothing
 * that is named by its place.
 */
object Mp4Tags {
    private const val HEADER = 8
    private const val VERSION = 4

    /** The kinds of value of an entry, as the list names them. */
    private const val TEXT = 1
    private const val JPEG = 13
    private const val PNG = 14

    /** The names of the entries of the list for the names that FLAC gives its tags. */
    private val names = mapOf("TITLE" to "©nam", "ARTIST" to "©ART", "ALBUM" to "©alb")

    /**
     * [initialization] with [tags], which have the names of the tags of a FLAC file, and [cover]
     * in the list of its box moov. The boxes udta, meta and ilst that are there already are kept,
     * and so is every entry of the list. Null when there is nothing to add, and when the bytes are
     * not the boxes of an initialization segment with one box moov.
     */
    fun tagged(
        initialization: ByteArray,
        tags: Map<String, String>,
        cover: FlacMp4.Picture?
    ): ByteArray? {
        val movie = boxes(initialization, 0, initialization.size)
            ?.singleOrNull { it.type == "moov" } ?: return null
        // The boxes that hold the list, from the outermost one, as far as they are there.
        val holders = mutableListOf(movie)
        for (type in listOf("udta", "meta", "ilst")) {
            val outer = holders.last()
            // The box meta has its version and flags in front of the boxes in it.
            val first = outer.at + HEADER + if (outer.type == "meta") VERSION else 0
            val inside = boxes(initialization, first, outer.end) ?: return null
            holders += inside.firstOrNull { it.type == type } ?: break
        }
        val last = holders.last()
        val present = if (last.type == "ilst") {
            boxes(initialization, last.at + HEADER, last.end)?.map { it.type } ?: return null
        } else {
            emptyList()
        }
        val entries = entries(tags, cover, present)
        if (entries.isEmpty()) return null
        return insert(initialization, holders, wrapped(entries, last.type))
    }

    /** [entries] in the boxes that are still to be made inside a box of the type [inside]. */
    private fun wrapped(entries: ByteArray, inside: String): ByteArray {
        if (inside == "ilst") return entries
        val list = box("ilst", entries)
        if (inside == "meta") return list
        // The box meta starts with its version and flags, and names the reader of its list.
        val handler = box("hdlr", ByteArray(8), ascii("mdirappl"), ByteArray(9))
        val meta = box("meta", ByteArray(VERSION), handler, list)
        return if (inside == "udta") meta else box("udta", meta)
    }

    /** [bytes] with [added] at the end of the last of [holders], which all grow by its length. */
    private fun insert(bytes: ByteArray, holders: List<Box>, added: ByteArray): ByteArray {
        val at = holders.last().end
        val out = bytes.copyOf(at) + added + bytes.copyOfRange(at, bytes.size)
        for (holder in holders) {
            ByteBuffer.wrap(out, holder.at, 4).putInt(holder.end - holder.at + added.size)
        }
        return out
    }

    /** The entries of [tags] and [cover] that are not among the [present] ones of the list. */
    private fun entries(
        tags: Map<String, String>,
        cover: FlacMp4.Picture?,
        present: List<String>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        for ((tag, name) in names) {
            val text = tags[tag]
            if (text != null && name !in present) {
                out.write(box(name, value(TEXT, text.toByteArray())))
            }
        }
        // The number of the song, and the number of songs of its album, which is not known.
        val number = tags["TRACKNUMBER"]?.toIntOrNull()?.takeIf { it in 1..0xffff }
        if (number != null && "trkn" !in present) {
            val pair = ByteBuffer.allocate(8).putShort(0).putShort(number.toShort()).array()
            out.write(box("trkn", value(0, pair)))
        }
        if (cover != null && "covr" !in present) {
            val kind = if (cover.mime == "image/png") PNG else JPEG
            out.write(box("covr", value(kind, cover.data)))
        }
        return out.toByteArray()
    }

    /** The box data of an entry: the kind of its value, a language that is none, and the value. */
    private fun value(kind: Int, bytes: ByteArray) = box("data", number(kind), ByteArray(4), bytes)

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(number(HEADER + parts.sumOf { it.size }))
        out.write(ascii(type))
        parts.forEach(out::write)
        return out.toByteArray()
    }

    private fun number(value: Int) = ByteBuffer.allocate(4).putInt(value).array()

    // The sign of copyright in the name of an entry is one byte of this set, and not two.
    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    private class Box(val type: String, val at: Int, val end: Int)

    /**
     * The boxes that fill [bytes] from [from] up to [to]. Null when they do not, and for a box
     * with a length of 64 bits or one that reaches to the end of the file, which an
     * initialization segment has no use for.
     */
    private fun boxes(bytes: ByteArray, from: Int, to: Int): List<Box>? {
        val found = mutableListOf<Box>()
        var at = from
        while (at < to) {
            if (to - at < HEADER) return null
            val size = ByteBuffer.wrap(bytes, at, 4).getInt()
            if (size < HEADER || size > to - at) return null
            found += Box(String(bytes, at + 4, 4, Charsets.ISO_8859_1), at, at + size)
            at += size
        }
        return found
    }
}
