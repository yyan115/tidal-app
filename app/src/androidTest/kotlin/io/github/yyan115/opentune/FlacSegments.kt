package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer

/** The FLAC file of the tests, cut into the files of a DASH stream: an initialisation file and two segments. */
class FlacSegments(asset: String = "night-walk.flac") {
    /** The audio frames of the FLAC file, without its metadata. */
    val frames: ByteArray
    val initialization: ByteArray
    val first: ByteArray
    val second: ByteArray

    init {
        val flac = InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use {
            it.readBytes()
        }
        // "fLaC", then metadata blocks that end with one that carries the last-block flag, then the frames.
        var position = 4
        var last = false
        while (!last) {
            last = flac[position].toInt() and 0x80 != 0
            position +=
                4 +
                (
                    ((flac[position + 1].toInt() and 255) shl 16) or
                        ((flac[position + 2].toInt() and 255) shl 8) or
                        (flac[position + 3].toInt() and 255)
                    )
        }
        frames = flac.copyOfRange(position, flac.size)
        val config = box("dfLa", ByteArray(4) + byteArrayOf(0, 0, 0, 34) + flac.copyOfRange(8, 42))
        val entry = box("fLaC", ByteArray(28) + config)
        val stsd = box("stsd", ByteArray(4) + byteArrayOf(0, 0, 0, 1) + entry)
        val handler = box("hdlr", ByteArray(8) + "soun".toByteArray() + ByteArray(4))
        initialization =
            box("ftyp", "iso6".toByteArray()) +
            box("moov", box("trak", box("mdia", handler + box("minf", box("stbl", stsd)))))
        // The second segment starts at a frame header, as the segments of a real download do.
        val split = (frames.size / 2 until frames.size - 1).first {
            frames[it] == 0xFF.toByte() &&
                (frames[it + 1].toInt() and 0xFE) == 0xF8
        }
        first = segment(frames.copyOfRange(0, split))
        second = segment(frames.copyOfRange(split, frames.size))
    }

    /** The manifest of the stream whose files are at [base]. */
    fun manifest(base: String): String =
        """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2S" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011">
        <Period><AdaptationSet mimeType="audio/mp4" segmentAlignment="true"><Representation id="1" codecs="flac" bandwidth="1000000" audioSamplingRate="96000">
        <BaseURL>$base</BaseURL><SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="init.mp4" media="seg${'$'}Number${'$'}.m4s"/>
        </Representation></AdaptationSet></Period></MPD>"""

    private fun segment(audio: ByteArray) =
        box("styp", ByteArray(8)) + box("moof", ByteArray(12)) + box("mdat", audio)

    private fun box(type: String, bytes: ByteArray) = ByteBuffer.allocate(
        8 + bytes.size
    ).putInt(8 + bytes.size).put(type.toByteArray(Charsets.US_ASCII)).put(bytes).array()
}
