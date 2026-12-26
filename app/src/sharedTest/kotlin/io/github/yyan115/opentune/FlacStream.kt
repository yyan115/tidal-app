package io.github.yyan115.opentune

import io.github.yyan115.opentune.Mp4Boxes.HEADER
import io.github.yyan115.opentune.Mp4Boxes.box
import io.github.yyan115.opentune.Mp4Boxes.full
import io.github.yyan115.opentune.Mp4Boxes.ints
import java.nio.ByteBuffer

/**
 * A FLAC file cut into the files of a DASH stream that a player can decode: an initialisation file
 * and media segments of whole FLAC frames, each with a table that gives the size and the length of
 * every frame. The manifest names the files, and the length that it gives is the length of the
 * file, so that a song of a fake service plays for as long as the recording lasts.
 *
 * [FlacSegments] cuts the same kind of file for the tests of the downloads, which read the bytes
 * and never decode them. The files here are the ones that a real stream of TIDAL has, so the
 * decoder of the phone reads them.
 */
class FlacStream(flac: ByteArray, segmentCount: Int = 2) {
    /** One FLAC frame: where it starts in the file, how many bytes it has and how many samples. */
    class Frame(val offset: Int, val size: Int, val samples: Int)

    val sampleRate: Int
    val channels: Int
    val bitsPerSample: Int
    val totalSamples: Long
    val frames: List<Frame>

    /** The samples of every segment but the last one, which holds the rest. */
    val segmentSamples: Long

    /** The initialisation file, which describes the track and holds no sample. */
    val initialization: ByteArray

    /** The media segments in order, the first one named seg1.m4s. */
    val segments: List<ByteArray>
    val seconds get() = totalSamples.toDouble() / sampleRate

    init {
        require(String(flac, 0, 4, Charsets.US_ASCII) == "fLaC") { "This is no FLAC file" }
        // The metadata blocks end with the one that carries the last-block flag. The first one
        // describes the stream and has 34 bytes.
        var position = 4
        do {
            val last = flac[position].toInt() and LAST_BLOCK != 0
            position += 4 + (ByteBuffer.wrap(flac, position, 4).int and 0xFFFFFF)
        } while (!last)
        val info = flac.copyOfRange(8, 8 + STREAM_INFO)
        val packed = ByteBuffer.wrap(info, 10, 8).long
        sampleRate = (packed ushr 44).toInt()
        channels = ((packed ushr 41) and 7).toInt() + 1
        bitsPerSample = ((packed ushr 36) and 31).toInt() + 1
        totalSamples = packed and 0xFFFFFFFFFL
        frames = cutFrames(flac, position)
        val held = frames.sumOf { it.samples.toLong() }
        check(held == totalSamples) { "The frames hold $held samples, the file says $totalSamples" }
        require(frames.dropLast(1).all { it.samples == frames[0].samples }) {
            "The frames differ in length, so the segments cannot have one nominal length"
        }
        val perSegment = (frames.size + segmentCount - 1) / segmentCount
        val groups = frames.chunked(perSegment)
        segmentSamples = groups[0].sumOf { it.samples.toLong() }
        initialization = initialization(info)
        var start = 0L
        segments = groups.mapIndexed { index, group ->
            segment(flac, group, index + 1, start).also { start += group.sumOf { it.samples } }
        }
    }

    /** The manifest of the stream whose files are at [base]. */
    fun manifest(base: String): String {
        val length = String.format(java.util.Locale.ROOT, "PT%.3fS", seconds)
        val bandwidth = segments.sumOf { it.size.toLong() } * 8 * sampleRate / totalSamples
        return """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="$length" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011">
            <Period><AdaptationSet mimeType="audio/mp4" segmentAlignment="true"><Representation id="1" codecs="flac" bandwidth="$bandwidth" audioSamplingRate="$sampleRate">
            <BaseURL>$base</BaseURL><SegmentTemplate timescale="$sampleRate" duration="$segmentSamples" startNumber="1" initialization="init.mp4" media="seg${'$'}Number${'$'}.m4s"/>
            </Representation></AdaptationSet></Period></MPD>"""
    }

    /** The files of the stream by their names. */
    fun files(): Map<String, ByteArray> =
        mapOf("init.mp4" to initialization) + segments.mapIndexed { index, bytes ->
            "seg${index + 1}.m4s" to bytes
        }

    private fun initialization(info: ByteArray): ByteArray {
        val config = full(
            "dfLa",
            0,
            byteArrayOf(LAST_BLOCK.toByte(), 0, 0, STREAM_INFO.toByte()) + info
        )
        // The samples come in the segments, so the tables of this file are empty.
        val table = listOf(
            full("stts", 0, ints(0)),
            full("stsc", 0, ints(0)),
            full("stsz", 0, ints(0, 0)),
            full("stco", 0, ints(0))
        )
        val movie = Mp4Boxes.movie(
            Mp4Boxes.soundEntry("fLaC", channels, bitsPerSample, sampleRate, config),
            sampleRate,
            0,
            table,
            box("mvex", full("trex", 0, ints(1, 1, 0, 0, 0)))
        )
        val brands = "iso6".toByteArray() + ints(0) + "iso6".toByteArray() + "msdh".toByteArray()
        return box("ftyp", brands) + movie
    }

    private fun segment(flac: ByteArray, group: List<Frame>, number: Int, start: Long): ByteArray {
        val table = group.fold(ByteArray(0)) { all, frame -> all + ints(frame.samples, frame.size) }
        fun movieFragment(offset: Int) = box(
            "moof",
            full("mfhd", 0, ints(number)),
            box(
                "traf",
                full("tfhd", DEFAULT_BASE_IS_MOOF, ints(1)),
                full("tfdt", 0, ints((start ushr 32).toInt(), start.toInt()), version = 1),
                full("trun", DURATION_AND_SIZE_AND_OFFSET, ints(group.size, offset) + table)
            )
        )
        // The offset of the samples is counted from the start of the fragment, past its own box and
        // the header of the data box.
        val fragment = movieFragment(movieFragment(0).size + HEADER)
        val data = group.fold(ByteArray(0)) { all, frame ->
            all + flac.copyOfRange(frame.offset, frame.offset + frame.size)
        }
        val brands = "msdh".toByteArray() + ints(0) + "msdh".toByteArray()
        return box("styp", brands) + fragment + box("mdat", data)
    }

    private companion object {
        const val STREAM_INFO = 34
        const val LAST_BLOCK = 0x80
        const val DEFAULT_BASE_IS_MOOF = 0x020000
        const val DURATION_AND_SIZE_AND_OFFSET = 0x000301

        /**
         * The frames of a FLAC file whose audio starts at [start], found by their headers. A frame
         * ends where the next header starts and the bytes up to there have a good checksum.
         */
        fun cutFrames(flac: ByteArray, start: Int): List<Frame> {
            val frames = mutableListOf<Frame>()
            var begin = start
            while (begin < flac.size) {
                val header = checkNotNull(Header.at(flac, begin)) { "No frame starts at $begin" }
                var end = begin + header.length
                while (end < flac.size &&
                    !(Header.at(flac, end) != null && crc16(flac, begin, end) == 0)
                ) {
                    end++
                }
                check(end < flac.size || crc16(flac, begin, end) == 0) {
                    "The last frame has a bad checksum"
                }
                frames += Frame(begin, end - begin, header.samples)
                begin = end
            }
            return frames
        }

        fun crc16(bytes: ByteArray, from: Int, to: Int): Int {
            var crc = 0
            for (index in from until to) {
                crc = crc xor ((bytes[index].toInt() and 0xFF) shl 8)
                repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x8005 else crc shl 1 }
                crc = crc and 0xFFFF
            }
            return crc
        }

        fun crc8(bytes: ByteArray, from: Int, to: Int): Int {
            var crc = 0
            for (index in from until to) {
                crc = crc xor (bytes[index].toInt() and 0xFF)
                repeat(8) { crc = if (crc and 0x80 != 0) (crc shl 1) xor 0x07 else crc shl 1 }
                crc = crc and 0xFF
            }
            return crc
        }
    }

    /** The header of a FLAC frame: its length in bytes and the samples that the frame holds. */
    private class Header(val length: Int, val samples: Int) {
        companion object {
            fun at(bytes: ByteArray, at: Int): Header? {
                if (at + 6 > bytes.size) return null
                fun unsigned(index: Int) = bytes[index].toInt() and 0xFF
                val blockCode = unsigned(at + 2) shr 4
                val rateCode = unsigned(at + 2) and 0xF
                val number = codedLength(unsigned(at + 4))
                val sync = unsigned(at) == 0xFF && unsigned(at + 1) and 0xFE == 0xF8 &&
                    unsigned(at + 3) and 1 == 0
                if (!sync || number == null || blockCode == 0 || rateCode == 15) return null
                // After the number of the frame come the length and the rate, when the codes say
                // so, and the checksum of the header.
                val blockAt = at + 4 + number
                val extraBlock = when (blockCode) {
                    6 -> 1
                    7 -> 2
                    else -> 0
                }
                val extraRate = when (rateCode) {
                    12 -> 1
                    13, 14 -> 2
                    else -> 0
                }
                val crcAt = blockAt + extraBlock + extraRate
                if (crcAt >= bytes.size) return null
                if (crc8(bytes, at, crcAt) != unsigned(crcAt)) return null
                val samples = when (blockCode) {
                    1 -> 192
                    6 -> unsigned(blockAt) + 1
                    7 -> (unsigned(blockAt) shl 8 or unsigned(blockAt + 1)) + 1
                    in 2..5 -> 576 shl (blockCode - 2)
                    else -> 256 shl (blockCode - 8)
                }
                return Header(crcAt + 1 - at, samples)
            }

            /** The bytes of a number coded like a character of UTF-8, from its first byte. */
            private fun codedLength(lead: Int): Int? = when {
                lead < 0x80 -> 1
                lead in 0xC0..0xDF -> 2
                lead in 0xE0..0xEF -> 3
                lead in 0xF0..0xF7 -> 4
                lead in 0xF8..0xFB -> 5
                lead in 0xFC..0xFD -> 6
                lead == 0xFE -> 7
                else -> null
            }
        }
    }
}
