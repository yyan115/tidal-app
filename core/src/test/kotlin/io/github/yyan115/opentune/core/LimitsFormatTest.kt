package io.github.yyan115.opentune.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The limits of the readers of audio files and answers: sizes that a file, a block or a text may
 * have, each tested with nothing, one, the limit itself and one above it.
 */
class LimitsFormatTest {
    private fun le(value: Int) = byteArrayOf(
        value.toByte(),
        (value shr 8).toByte(),
        (value shr 16).toByte(),
        (value shr 24).toByte()
    )

    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    // The headers of audio files

    private fun flacHead(size: Int): ByteArray {
        val full = ByteArray(26)
        ascii("fLaC").copyInto(full)
        // 44.1 kHz in 20 bits from byte 18, then 3 bits of channels and 5 bits of depth: 16 bits.
        full[18] = 0x0A
        full[19] = 0xC4.toByte()
        full[20] = 0x40
        full[21] = 0xF0.toByte()
        return full.copyOf(size)
    }

    @Test fun aFlacHeaderNeedsItsFirstTwentySixBytes() {
        for (size in edges(26) + 25) {
            val info = AudioHeaders.flac(flacHead(size))
            if (size < 26) {
                assertNull("$size bytes", info)
            } else {
                assertEquals("$size bytes", AudioFormatInfo("FLAC", 16, 44_100), info)
            }
        }
    }

    private val format = ascii("fmt ") + le(16) + ByteArray(4) + le(96_000) + ByteArray(6) +
        byteArrayOf(24, 0)

    private fun wav(vararg before: ByteArray) = ascii("RIFF") + le(0) + ascii("WAVE") +
        before.fold(ByteArray(0)) { all, chunk -> all + chunk } + format

    private fun assertWavFromLength(whole: ByteArray, needed: Int) {
        for (size in 0..whole.size + 1) {
            val info = AudioHeaders.wav(whole.copyOf(size))
            if (size < needed) {
                assertNull("$size of ${whole.size} bytes", info)
            } else {
                assertEquals(
                    "$size of ${whole.size} bytes",
                    AudioFormatInfo("WAV", 24, 96_000),
                    info
                )
            }
        }
    }

    @Test fun aWavHeaderNeedsThirtySixBytesAndTheWholeFormatChunk() {
        assertWavFromLength(wav(), 36)
    }

    @Test fun theFormatChunkBehindAnotherChunkNeedsItsOwnSixteenBytes() {
        assertWavFromLength(wav(ascii("junk") + le(0)), 44)
        assertWavFromLength(wav(ascii("junk") + le(3) + ByteArray(4)), 48)
    }

    // Release dates and lyrics

    @Test fun aReleaseYearIsTheFirstFourSignsOfTheDate() {
        val expected = mapOf("" to "", "2" to "2", "2026" to "2026", "20261" to "2026")
        for ((date, year) in expected) {
            val release = JsonCodec.release(
                JSONObject().put("id", 1).put("title", "A").put("releaseDate", date),
                ReleaseType.ALBUM
            )
            assertEquals("date '$date'", year, release.subtitle)
        }
    }

    @Test fun aLyricsTimeHasOneToThreeDigitsOfMinutesAndOfFraction() {
        val times = mapOf(
            "[00:01]" to 1_000L,
            "[00:01.5]" to 1_500L,
            "[00:01.12]" to 1_120L,
            "[00:01.123]" to 1_123L,
            "[0:01]" to 1_000L,
            "[999:59.999]" to 999 * 60_000L + 59_999,
            "[1000:00]" to null,
            "[:01]" to null,
            "[00:01.1234]" to null
        )
        for ((stamp, time) in times) {
            val lines = LyricsParser.parseLrc("$stamp text")
            assertEquals(stamp, time, lines.singleOrNull()?.timeMs)
        }
    }

    // The manifest of a stream

    private fun manifestResponse(manifest: String) = JSONObject().apply {
        put("manifestMimeType", "application/vnd.tidal.bts")
        put("manifest", Base64.getEncoder().encodeToString(manifest.toByteArray()))
        put("assetPresentation", "FULL")
        put("audioQuality", "LOSSLESS")
        put("bitDepth", 16)
        put("sampleRate", 44100)
    }

    @Test fun aManifestOfTwoMillionSignsIsReadAndOneMoreIsRefused() {
        val start = """{"urls":["https://audio.example/a.flac"],"mimeType":"audio/flac","""
        val end = """"codecs":"flac","encryptionType":"NONE"}"""
        val shortest = start.length + end.length
        for (size in edges(2_000_000)) {
            // Spaces between the members of the object are part of the text and change nothing.
            val text = if (size >= shortest) start + " ".repeat(size - shortest) + end else "x"
            val answer = manifestResponse(text)
            when {
                size > 2_000_000 -> {
                    val error = assertThrows(ServiceException::class.java) {
                        val _ = StreamManifest.parse(answer)
                    }
                    assertEquals(502, error.status)
                    assertTrue(error.message!!.contains("unsupported XML declarations"))
                }

                size >= shortest -> assertEquals("flac", StreamManifest.parse(answer).codec)

                else -> assertThrows(Exception::class.java) { val _ = StreamManifest.parse(answer) }
            }
        }
    }

    // FLAC in MP4

    private fun box(type: String, bytes: ByteArray) = ByteBuffer.allocate(8 + bytes.size)
        .putInt(8 + bytes.size).put(ascii(type)).put(bytes).array()

    private fun initialization(
        handler: ByteArray = ByteArray(8) + ascii("soun") + ByteArray(4),
        descriptions: ByteArray? = null,
        entry: ByteArray? = null,
        config: ByteArray = ByteArray(4) + byteArrayOf(0, 0, 0, 34) + ByteArray(34),
        trailing: ByteArray = ByteArray(0)
    ): ByteArray {
        val dfLa = box("dfLa", config + trailing)
        val sample = box("fLaC", entry ?: (ByteArray(28) + dfLa))
        val stsd = box("stsd", descriptions ?: (ByteArray(4) + byteArrayOf(0, 0, 0, 1) + sample))
        return box("ftyp", ascii("iso6")) + box(
            "moov",
            box("trak", box("mdia", box("hdlr", handler) + box("minf", box("stbl", stsd))))
        )
    }

    private fun refusedWith(part: String, initialization: ByteArray) {
        val error =
            assertThrows(IOException::class.java) { val _ = FlacMp4.flacHeader(initialization) }
        assertTrue("'${error.message}' names $part", error.message!!.contains(part))
    }

    @Test fun theBoxesOfTheInitializationNeedTheirOwnMinimumSizes() {
        assertNotNull(FlacMp4.flacHeader(initialization()))
        refusedWith("single audio track", initialization(handler = ByteArray(8) + ascii("sou")))
        refusedWith("multiple sample descriptions", initialization(descriptions = ByteArray(7)))
        refusedWith("sample entry", initialization(entry = ByteArray(27)))
        refusedWith("dfLa", initialization(entry = ByteArray(28)))
        refusedWith("FLAC configuration", initialization(config = ByteArray(41)))
    }

    @Test fun theStreamInfoBlockHasThirtyFourBytesAndNoPartOfABlockMayFollow() {
        val info = ByteArray(4) + byteArrayOf(0, 0, 0, 35) + ByteArray(35)
        refusedWith("Invalid FLAC metadata", initialization(config = info))
        for (extra in 1..3) {
            refusedWith("Truncated FLAC", initialization(trailing = ByteArray(extra)))
        }
        // Four bytes are the header of a padding block of length 0.
        assertNotNull(FlacMp4.flacHeader(initialization(trailing = byteArrayOf(1, 0, 0, 0))))
        refusedWith("Invalid FLAC metadata", initialization(trailing = byteArrayOf(1, 0, 0, 1)))
        assertNotNull(FlacMp4.flacHeader(initialization(trailing = byteArrayOf(1, 0, 0, 1, 7))))
    }

    @Test fun aBoxNeedsItsHeaderAndTheInitializationMayHoldTwoMebibytes() {
        val whole = initialization()
        for (extra in listOf(7, 15)) {
            refusedWith("Truncated MP4 box", whole + ByteArray(extra).also { it[3] = 1 })
        }
        assertNotNull(FlacMp4.flacHeader(whole + box("free", ByteArray(0))))
        val extended = byteArrayOf(0, 0, 0, 1) + ascii("free") + ByteArray(7) + byteArrayOf(16)
        assertNotNull(FlacMp4.flacHeader(whole + extended))
        refusedWith("Invalid MP4 box size", whole + byteArrayOf(0, 0, 0, 7) + ascii("free"))
        val limit = 2 * 1024 * 1024
        for (size in listOf(0, 1, limit, limit + 1)) {
            val error = assertThrows(IOException::class.java) {
                val _ = FlacMp4.flacHeader(ByteArray(size))
            }
            assertEquals("$size bytes", size > limit, error.message!!.contains("too large"))
        }
    }

    private fun usable(mime: String, size: Int) = try {
        val tags = linkedMapOf("TITLE" to "x")
        val _ = FlacMp4.flacHeader(initialization(), tags, FlacMp4.Picture(mime, ByteArray(size)))
        true
    } catch (refused: IOException) {
        false
    }

    @Test fun aCoverHasOneByteToEightMebibytesAndANameOfOneToSixtyFourSigns() {
        for (size in edges(8 * 1024 * 1024)) {
            assertEquals("$size bytes", size in 1..8 * 1024 * 1024, usable("image/jpeg", size))
        }
        for (length in edges(64)) {
            assertEquals("$length signs", length in 1..64, usable("a".repeat(length), 1))
        }
        for (code in listOf(31, 32, 126, 127)) {
            assertEquals("sign $code", code in 32..126, usable(code.toChar().toString(), 1))
        }
    }

    private fun usable(tags: Map<String, String>) = try {
        val _ = FlacMp4.flacHeader(initialization(), tags)
        true
    } catch (refused: IllegalArgumentException) {
        false
    }

    @Test fun aFileHasUpToSixtyFourTagsAndEachTextHasUpToTwoHundredFiftySixKibibytes() {
        for (count in edges(64)) {
            val tags = (1..count).associate { "T$it" to "v" }
            assertEquals("$count tags", count <= 64, usable(tags))
        }
        val limit = 256 * 1024
        for (size in edges(limit)) {
            // The text is the key, the equals sign and the value.
            val tags = mapOf("T" to "a".repeat(maxOf(size - 2, 0)))
            assertEquals("$size bytes", size <= limit, usable(tags))
        }
    }

    @Test fun allTagsTogetherHaveUpToTwoMebibytes() {
        // The block holds 16 bytes for the vendor and the count and 4 for each text, so that 8
        // texts of 262,138 bytes fill it to the last byte.
        fun tags(extra: Int) = (1..8).associate {
            "T$it" to "a".repeat(262_135 + if (it == 1) extra else 0)
        }
        assertTrue(usable(tags(0)))
        assertEquals(false, usable(tags(1)))
    }

    // MP4 media segments

    private fun segment(size: Int, body: ByteArray) = ByteBuffer.allocate(8 + body.size)
        .putInt(size).put(ascii("mdat")).put(body).array()

    private fun copied(segment: ByteArray) = ByteArrayOutputStream().also {
        val _ = FlacMp4.copyFrames(ByteArrayInputStream(segment), it)
    }.toByteArray()

    @Test fun aMediaBoxHasAHeaderOfEightBytesAndAtLeastTwoBytesOfAudio() {
        val frame = byteArrayOf(255.toByte(), 248.toByte())
        for (size in listOf(1, 7)) {
            assertThrows("size $size", IOException::class.java) {
                val _ = copied(segment(size, frame))
            }
        }
        for (audio in 0..1) {
            assertThrows("$audio bytes", IOException::class.java) {
                val _ = copied(segment(8 + audio, frame.copyOf(audio)))
            }
        }
        assertEquals(2, copied(segment(10, frame)).size)
    }

    /** A stream of zeros after the first two bytes, which are the header of a frame. */
    private class Frames(private var left: Long) : InputStream() {
        private var position = 0L
        override fun read(): Int {
            if (left <= 0) return -1
            left--
            return when (position++) {
                0L -> 255
                1L -> 248
                else -> 0
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left <= 0) return -1
            val count = minOf(length.toLong(), left).toInt()
            java.util.Arrays.fill(buffer, offset, offset + count, 0)
            for (i in 0 until minOf(count, 2)) {
                if (position + i < 2) buffer[offset + i] = if (position + i == 0L) -1 else -8
            }
            position += count
            left -= count
            return count
        }
    }

    private class Counting : OutputStream() {
        override fun write(byte: Int) {}
        override fun write(buffer: ByteArray, offset: Int, length: Int) {}
    }

    @Test fun aSegmentHasUpToTwoHundredFiftySixMebibytes() {
        val limit = 256L * 1024 * 1024
        for (size in listOf(limit - 1, limit, limit + 1)) {
            val header = ByteBuffer.allocate(16).putInt(1).put(ascii("mdat")).putLong(size).array()
            val stream = SequenceInputStream(ByteArrayInputStream(header), Frames(size - 16))
            if (size <= limit) {
                assertEquals("size $size", size - 16, FlacMp4.copyFrames(stream, Counting()))
            } else {
                assertThrows("size $size", IOException::class.java) {
                    val _ = FlacMp4.copyFrames(stream, Counting())
                }
            }
        }
    }
}
