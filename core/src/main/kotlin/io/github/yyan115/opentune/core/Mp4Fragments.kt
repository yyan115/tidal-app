package io.github.yyan115.opentune.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * The segments of a fragmented MP4 file of one track of sound, and the index that tells a player
 * where each of them lies: the box sidx of ISO/IEC 14496-12, 8.16.3. A download of AAC is such a
 * file. The segments that TIDAL sends follow each other in it, and without an index a player
 * cannot seek.
 *
 * The readers take any bytes. What makes no sense to them gives null, or ends the list of the
 * segments before it.
 */
object Mp4Fragments {
    /** The most segments that are read of one file, which is more than four days of sound. */
    private const val MAX_SEGMENTS = 100_000

    /** The most bytes of a box that is read into memory. A list of samples is the largest one. */
    private const val MAX_BOX = 1L shl 20

    /** The most boxes that a segment or an initialization segment of a stream has. */
    private const val MAX_BOXES = 10_000

    /** The most segments that the box sidx can count. */
    private const val MAX_REFERENCES = 65_535

    /** The track of sound of a file. Its times count in [timescale] steps a second. */
    class Track(val id: Int, val timescale: Long, val defaultDuration: Long)

    /** A segment of [size] bytes, whose sound starts at [start] and lasts [duration]. */
    data class Segment(val size: Long, val start: Long, val duration: Long)

    /** The segments of a file, which follow each other from its byte [firstByte] on. */
    class Index(val timescale: Long, val firstByte: Long, val segments: List<Segment>)

    /** A box of the file that the reader does not understand. */
    private class Unreadable : Exception()

    /**
     * The track of the initialization segment of a stream. Null when it is not the one track of
     * sound of a file that is split into segments, and when the file has an index already.
     */
    fun track(initialization: InputStream): Track? = readable {
        val boxes = Boxes(initialization)
        var track: Track? = null
        var indexed = false
        boxes.each { box ->
            indexed = indexed || box.type == "sidx"
            if (box.type == "moov") track = movie(boxes, box)
            boxes.finish(box)
        }
        track.takeUnless { indexed }
    }

    /**
     * What one segment of a stream holds, without the index that it may have of its own, which
     * [copyWithoutIndex] leaves out. Null when it is no whole segment of [track].
     */
    fun segment(track: Track, input: InputStream): Segment? = readable {
        val boxes = Boxes(input)
        var size = 0L
        var start: Long? = null
        var duration = 0L
        var sound = false
        boxes.each { box ->
            if (box.type == "moof") {
                val fragment = fragment(boxes, box, track)
                start = start ?: fragment.start
                duration += fragment.duration
            }
            sound = sound || (box.type == "mdat" && start != null)
            boxes.finish(box)
            if (box.type != "sidx") size += boxes.position - box.at
        }
        start?.takeIf { sound }?.let { Segment(size, it, duration) }
    }

    /** Copies a segment that [segment] has read, without the boxes sidx. */
    fun copyWithoutIndex(input: InputStream, output: OutputStream) {
        val boxes = Boxes(input)
        try {
            boxes.each { box ->
                if (box.type == "sidx") {
                    boxes.finish(box)
                } else {
                    output.write(box.header)
                    boxes.copy(box, output)
                }
            }
        } catch (damaged: Unreadable) {
            throw IOException("Invalid MP4 segment box size.", damaged)
        }
    }

    /**
     * The box sidx for the [segments], which stand right behind it, one after the other. Null when
     * the box cannot hold their number or their length.
     */
    fun index(track: Track, segments: List<Segment>): ByteArray? {
        val timed = timed(segments)
        if (timed.size !in 1..MAX_REFERENCES || timed.size != segments.size) return null
        val fits = timed.all { it.size <= Int.MAX_VALUE && it.duration <= UInt.MAX_VALUE.toLong() }
        if (!fits) return null
        val box = ByteBuffer.allocate(40 + timed.size * 12)
        box.putInt(box.capacity()).put("sidx".toByteArray(Charsets.US_ASCII))
        // Version 1, which has 64 bits for the times.
        box.putInt(1 shl 24).putInt(track.id).putInt(track.timescale.toInt())
        box.putLong(timed.first().start).putLong(0)
        box.putShort(0).putShort(timed.size.toShort())
        for (segment in timed) {
            box.putInt(segment.size.toInt()).putInt(segment.duration.toInt())
            // Each segment starts with a sample that a player can start with.
            box.putInt(0x90000000.toInt())
        }
        return box.array()
    }

    /**
     * The segments of the file that [input] reads from its start. The sound itself is skipped. A
     * segment that the file does not hold to its end, or that follows a box that makes no sense, is
     * not listed. Null when the file has no such segment, when it is no file of one track of sound,
     * and when it has an index already.
     */
    fun read(input: InputStream): Index? {
        val found = Found()
        try {
            val boxes = Boxes(input)
            while (found.count < MAX_SEGMENTS) {
                val box = boxes.next() ?: break
                if (box.type == "sidx" || !found.take(boxes, box)) return null
            }
        } catch (_: Unreadable) {
            //noinspection SilentCatch: the segments before the damage are listed, as of a cut file
        } catch (_: EOFException) {
            //noinspection SilentCatch: the file ends inside a box, and what is before it is listed
        }
        return found.index()
    }

    /** The segments that [read] has found so far. */
    private class Found {
        private var track: Track? = null
        private val segments = mutableListOf<Segment>()
        private var firstByte = 0L

        /** The segment whose sound is not read yet, with the place of its box moof. */
        private var fragment: Segment? = null
        private var fragmentAt = 0L

        /** The end of the last segment whose sound the file holds to its end. */
        private var end = 0L
        val count get() = segments.size

        /** Takes a box of the file. False for a file whose segments are not read. */
        fun take(boxes: Boxes, box: Box): Boolean {
            when (box.type) {
                "moov" -> track = movie(boxes, box) ?: return false

                "moof" -> {
                    fragment = fragment(boxes, box, track ?: return false)
                    fragmentAt = box.at
                }
            }
            boxes.finish(box)
            if (box.type == "mdat") sound(boxes.position)
            return true
        }

        private fun sound(boxEnd: Long) {
            val next = fragment
            if (next != null) {
                if (segments.isEmpty()) firstByte = fragmentAt
                val before = segments.lastOrNull()
                if (before != null && next.start <= before.start) throw Unreadable()
                // The segment before this one reaches to here.
                if (before != null) {
                    segments[segments.lastIndex] =
                        before.copy(size = fragmentAt - end + before.size)
                }
                segments += next.copy(size = boxEnd - fragmentAt)
                fragment = null
            } else if (segments.isNotEmpty()) {
                segments[segments.lastIndex] =
                    segments.last().let { it.copy(size = it.size + boxEnd - end) }
            }
            end = boxEnd
        }

        fun index(): Index? = track?.takeIf { segments.isNotEmpty() }?.let {
            Index(it.timescale, firstByte, timed(segments))
        }
    }

    /**
     * The [segments] with the time up to the next one as the length of each, so that the times of
     * the index are the times of the segments. It ends before a segment that does not start after
     * the one before it.
     */
    private fun timed(segments: List<Segment>): List<Segment> = segments.indices.map { at ->
        val next = segments.getOrNull(at + 1) ?: return@map segments[at]
        segments[at].copy(duration = next.start - segments[at].start)
    }.takeWhile { it.duration >= 0 }

    /** The one track of sound of a file in segments, or null. */
    private fun movie(boxes: Boxes, movie: Box): Track? {
        var tracks = 0
        var id = 0
        var timescale = 0L
        var handler = ""
        val durations = mutableMapOf<Int, Long>()
        boxes.children(movie) { part ->
            when (part.type) {
                "trak" -> {
                    tracks++
                    boxes.children(part) { inner ->
                        when (inner.type) {
                            "tkhd" -> id = boxes.fields(inner).after(8, 16).int()

                            "mdia" -> boxes.children(inner) { media ->
                                when (media.type) {
                                    "mdhd" ->
                                        timescale =
                                            boxes.fields(media).after(8, 16).unsigned()

                                    "hdlr" -> handler = boxes.fields(media).behind(8).name()
                                }
                            }
                        }
                    }
                }

                "mvex" -> boxes.children(part) { defaults ->
                    if (defaults.type == "trex") {
                        val fields = boxes.fields(defaults).behind(4)
                        durations[fields.int()] = fields.behind(4).unsigned()
                    }
                }
            }
        }
        val duration = durations[id] ?: return null
        val sound = tracks == 1 && handler == "soun" && timescale > 0
        return if (sound) Track(id, timescale, duration) else null
    }

    /** The start and the length of the samples of [track] in the box moof. */
    private fun fragment(boxes: Boxes, fragment: Box, track: Track): Segment {
        var start: Long? = null
        var duration = 0L
        boxes.children(fragment) { part ->
            if (part.type == "traf") {
                var usual = track.defaultDuration
                var own = false
                boxes.children(part) { inner ->
                    when (inner.type) {
                        "tfhd" -> {
                            val fields = boxes.fields(inner)
                            val flags = fields.int()
                            own = fields.int() == track.id
                            if (flags and 0x1 != 0) fields.skip(8)
                            if (flags and 0x2 != 0) fields.skip(4)
                            if (flags and 0x8 != 0) usual = fields.unsigned()
                        }

                        "tfdt" -> if (own && start == null) {
                            val fields = boxes.fields(inner)
                            val wide = fields.version() == 1
                            fields.skip(4)
                            start = if (wide) fields.long() else fields.unsigned()
                        }

                        "trun" -> if (own) duration += samples(boxes.fields(inner), usual)
                    }
                }
            }
        }
        val known = start?.takeIf { it >= 0 && duration > 0 } ?: throw Unreadable()
        return Segment(0, known, duration)
    }

    /** The length of the samples that a box trun lists. */
    private fun samples(fields: Fields, usual: Long): Long {
        val flags = fields.int()
        val count = fields.unsigned()
        if (flags and 0x1 != 0) fields.skip(4)
        if (flags and 0x4 != 0) fields.skip(4)
        if (flags and 0x100 == 0) {
            if (count > MAX_BOX || usual <= 0) throw Unreadable()
            return count * usual
        }
        // The size, the flags and the time offset of a sample, each of them when the box has it.
        val rest = Integer.bitCount(flags and 0xE00) * 4
        var total = 0L
        for (sample in 0 until count) {
            total += fields.unsigned()
            fields.skip(rest)
        }
        return total
    }

    private inline fun <T> readable(read: () -> T?): T? = try {
        read()
    } catch (_: Unreadable) {
        //noinspection SilentCatch: the answer null says that these bytes are not read
        null
    } catch (_: EOFException) {
        //noinspection SilentCatch: the answer null says that these bytes end too early
        null
    }

    /** The fields of a box, which are read one after the other. */
    private class Fields(private val data: ByteBuffer) {
        fun version(): Int =
            if (data.limit() == 0) throw Unreadable() else data.get(0).toInt() and 255
        fun skip(count: Int) {
            if (data.remaining() < count) throw Unreadable()
            data.position(data.position() + count)
        }

        /** The fields behind the first `count` bytes of those that are left. */
        fun behind(count: Int) = apply { skip(count) }

        /** Skips the fields that have [short] bytes in version 0 and [long] bytes in version 1. */
        fun after(short: Int, long: Int) = behind(4).behind(if (version() == 0) short else long)
        fun int(): Int = if (data.remaining() < 4) throw Unreadable() else data.getInt()
        fun unsigned(): Long = int().toLong() and 0xFFFF_FFFFL
        fun long(): Long = if (data.remaining() < 8) throw Unreadable() else data.getLong()
        fun name(): String = String(ByteArray(4).also { data.putInto(it) }, Charsets.US_ASCII)
        private fun ByteBuffer.putInto(into: ByteArray) {
            if (remaining() < into.size) throw Unreadable()
            val _ = get(into)
        }
    }

    /**
     * A box that starts at the byte [at] and is [body] bytes long behind its [header]. A box that
     * reaches to the end of the data has no length.
     */
    private class Box(val type: String, val at: Long, val body: Long?, val header: ByteArray) {
        val end get() = body?.let { at + header.size + it } ?: Long.MAX_VALUE
    }

    /** The boxes of a file, read from its start to its end. */
    private class Boxes(private val input: InputStream) {
        var position = 0L
            private set

        /** The next box, or null at the end of the data. */
        fun next(): Box? {
            val at = position
            val first = input.read()
            if (first < 0) return null
            position++
            val header = ByteArray(8).also { it[0] = first.toByte() }
            fill(header, 1)
            var size = ByteBuffer.wrap(header).getInt().toLong() and 0xFFFF_FFFFL
            val type = String(header, 4, 4, Charsets.US_ASCII)
            var whole = header
            if (size == 1L) {
                whole = header.copyOf(16).also { fill(it, 8) }
                size = ByteBuffer.wrap(whole, 8, 8).getLong()
            }
            if (size != 0L && size < whole.size) throw Unreadable()
            if (size > Long.MAX_VALUE - at) throw Unreadable()
            return Box(type, at, if (size == 0L) null else size - whole.size, whole)
        }

        /** Runs [action] for each box to the end of the data. */
        fun each(action: (Box) -> Unit) {
            for (round in 0 until MAX_BOXES) action(next() ?: return)
            if (next() != null) throw Unreadable()
        }

        /** Runs [action] for each box inside [box]. */
        fun children(box: Box, action: (Box) -> Unit) {
            while (position < box.end) {
                val child = next() ?: break
                if (child.end > box.end) throw Unreadable()
                action(child)
                finish(child)
            }
        }

        /** The fields of [box], which is read as a whole. */
        fun fields(box: Box): Fields {
            val length = box.body?.takeIf { it <= MAX_BOX } ?: throw Unreadable()
            val data = ByteArray(length.toInt()).also { fill(it, 0) }
            return Fields(ByteBuffer.wrap(data))
        }

        /** Goes to the end of [box], which the data holds as a whole. */
        fun finish(box: Box) {
            if (box.body == null) {
                copy(box, null)
                return
            }
            var left = box.end - position
            while (left > 0) {
                // A stream of a file skips past its end without a word, so the last byte is read.
                val skipped = if (left > 1) input.skip(left - 1) else 0
                if (skipped > 0) {
                    position += skipped
                    left -= skipped
                } else if (input.read() >= 0) {
                    position++
                    left--
                } else {
                    throw EOFException("Truncated MP4 box.")
                }
            }
        }

        /** Reads the body of [box] and writes it to [output] when there is one. */
        fun copy(box: Box, output: OutputStream?) {
            val buffer = ByteArray(64 * 1024)
            while (position < box.end) {
                val wanted = minOf(buffer.size.toLong(), box.end - position).toInt()
                val count = input.read(buffer, 0, wanted)
                if (count < 0) {
                    if (box.body == null) return
                    throw EOFException("Truncated MP4 box.")
                }
                output?.write(buffer, 0, count)
                position += count
            }
        }

        private fun fill(into: ByteArray, from: Int) {
            var at = from
            while (at < into.size) {
                val count = input.read(into, at, into.size - at)
                if (count < 0) throw EOFException("Truncated MP4 box.")
                at += count
                position += count
            }
        }
    }
}
