package io.github.yyan115.opentune.core

import io.kotest.property.checkAll
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Song files whose first bytes are damaged. The reader of a header gives the format, nothing, or a
 * clean error, and it always ends.
 */
class BrokenSongFilesTest {
    private fun bytes(write: ByteArrayOutputStream.() -> Unit) =
        ByteArrayOutputStream().apply(write).toByteArray()
    private fun ByteArrayOutputStream.big(value: Int) {
        repeat(4) { write(value ushr (24 - it * 8)) }
    }
    private fun ByteArrayOutputStream.little(value: Int, size: Int = 4) {
        repeat(size) { write(value ushr (it * 8)) }
    }
    private fun ByteArrayOutputStream.ascii(text: String) =
        write(text.toByteArray(Charsets.US_ASCII))

    /** The first block of a FLAC file: 4096 samples a block, 96 kHz, two channels, 24 bits. */
    private val streamInfo = bytes {
        little(0x00100010)
        write(ByteArray(6))
        write(byteArrayOf(0x17, 0x70, 0x03, 0x70))
        write(ByteArray(20))
    }
    private val flac = bytes {
        ascii("fLaC")
        write(0x80)
        write(byteArrayOf(0, 0, 34))
        write(streamInfo)
        write(ByteArray(20))
    }
    private val wav = bytes {
        ascii("RIFF")
        little(1_000)
        ascii("WAVE")
        ascii("LIST")
        little(10)
        write(ByteArray(10))
        ascii("fmt ")
        little(16)
        little(1, 2)
        little(2, 2)
        little(96_000)
        little(576_000)
        little(6, 2)
        little(24, 2)
        ascii("data")
        little(100)
        write(ByteArray(40))
    }

    private fun box(type: String, vararg parts: ByteArray) = bytes {
        big(8 + parts.sumOf { it.size })
        ascii(type)
        parts.forEach { write(it) }
    }
    private val initialization = run {
        val config = box("dfLa", ByteArray(4), byteArrayOf(0x80.toByte(), 0, 0, 34), streamInfo)
        val entry = box("fLaC", ByteArray(28), config)
        val descriptions = box("stsd", ByteArray(4), bytes { big(1) }, entry)
        val handler = box("hdlr", ByteArray(8), bytes { ascii("soun") }, ByteArray(13))
        box(
            "ftyp",
            bytes {
                ascii("iso6")
                big(0)
            }
        ) + box(
            "moov",
            box("mvhd", ByteArray(20)),
            box("trak", box("mdia", handler, box("minf", box("stbl", descriptions))))
        )
    }
    private val segment = box("moof", box("mfhd", ByteArray(8))) +
        box("mdat", byteArrayOf(0xFF.toByte(), 0xF8.toByte()), ByteArray(60) { it.toByte() })

    @Test fun theUndamagedFilesAreRead() {
        assertEquals(AudioFormatInfo("FLAC", 24, 96_000), AudioHeaders.flac(flac))
        assertEquals(AudioFormatInfo("WAV", 24, 96_000), AudioHeaders.wav(wav))
        assertEquals(42, FlacMp4.flacHeader(initialization).size)
        assertEquals(62L, FlacMp4.copyFrames(segment.inputStream(), ByteArrayOutputStream()))
    }

    private fun broken(times: Int, file: ByteArray, read: (ByteArray) -> Any?) = runBlocking<Unit> {
        checkAll(Generated.cases(times), Broken.files(file)) { bytes ->
            Broken.readOrRefuse({ bytes.joinToString("") { "%02x".format(it) } }) { read(bytes) }
        }
    }

    @Test fun flacHeaders() = broken(20_000, flac) { AudioHeaders.flac(it)?.label }

    @Test fun wavHeaders() = broken(20_000, wav) { AudioHeaders.wav(it)?.label }

    @Test fun downloadedSongs() = broken(20_000, initialization) {
        FlacMp4.flacHeader(
            it,
            mapOf("TITLE" to "Song"),
            FlacMp4.Picture("image/jpeg", ByteArray(10))
        )
    }

    @Test fun downloadedSegments() = broken(20_000, segment) {
        FlacMp4.copyFrames(it.inputStream(), ByteArrayOutputStream())
    }

    /** A fragmented MP4 of one track of sound, with one segment of two samples. */
    private val fragmented = run {
        fun words(vararg values: Int) = bytes { values.forEach { big(it) } }
        val track = box(
            "trak",
            box("tkhd", words(0, 0, 0, 1)),
            box(
                "mdia",
                box("mdhd", words(0, 0, 0, 44_100)),
                box("hdlr", words(0, 0), bytes { ascii("soun") })
            )
        )
        box("moov", track, box("mvex", box("trex", words(0, 1, 1, 0)))) +
            box(
                "moof",
                box(
                    "traf",
                    box("tfhd", words(0x08, 1, 1_024)),
                    box("tfdt", words(0, 0)),
                    box("trun", words(0, 2))
                )
            ) + box("mdat", ByteArray(20))
    }

    @Test fun theUndamagedSegmentsAreFound() {
        assertEquals(1, Mp4Fragments.read(fragmented.inputStream())?.segments?.size)
    }

    @Test fun fragmentedSongs() = broken(20_000, fragmented) {
        val _ = Mp4Fragments.read(it.inputStream())
        val track = Mp4Fragments.track(it.inputStream())
        track?.let { known -> Mp4Fragments.segment(known, it.inputStream()) }
    }
}
