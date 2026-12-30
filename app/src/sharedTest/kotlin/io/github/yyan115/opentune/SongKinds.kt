package io.github.yyan115.opentune

import kotlin.math.PI
import kotlin.math.sin

/**
 * A kind of song file: a container and the format of the audio in it. Either [pcm] says how the
 * samples are stored, or [codec] is the type that a decoder of the phone has to have. [bits] is the
 * depth of a sample when the file says it, and [millis] is the length. [readable] is false for a
 * kind that the player does not know.
 */
class SongKind(
    val name: String,
    val extension: String,
    val pcm: Pcm? = null,
    val codec: String? = null,
    val bits: Int? = pcm?.bits,
    val rate: Int = SongKinds.RATE,
    val readable: Boolean = true,
    val millis: Long = SongKinds.MILLIS.toLong(),
    private val make: (asset: (String) -> ByteArray) -> ByteArray
) {
    /** Whether the library takes the file. Android opens no WAV file with samples of 64 bits. */
    val taken: Boolean get() = readable && !(extension == "wav" && bits == 64)

    private var made: ByteArray? = null

    /**
     * The bytes of a song of this kind. [asset] reads one of the recordings of the tests. They are
     * made once, because the checksums of a file take longer than reading it, and each caller gets
     * a copy that it may change.
     */
    fun file(asset: (String) -> ByteArray): ByteArray =
        (made ?: make(asset).also { made = it }).copyOf()

    /** The name, the depth and the rate of the audio as the library shows them. */
    val label: String
        get() {
            val codecs = mapOf(
                "audio/flac" to "FLAC",
                "audio/alac" to "ALAC",
                "audio/mp4a-latm" to "AAC",
                "audio/mpeg" to "MP3",
                "audio/mpeg-L2" to "MP2",
                "audio/opus" to "Opus",
                "audio/3gpp" to "AMR"
            )
            val codec = if (extension == "wav") "WAV" else codec?.let(codecs::getValue) ?: "PCM"
            val depth = bits?.let { " · $it-bit" }.orEmpty()
            return "$codec$depth · ${rate / 1_000}.${rate % 1_000 / 100} kHz"
        }

    override fun toString() = name
}

/**
 * Every kind of file that a listener can add, each as a song of the same tone. An import takes what
 * Android can open, which is more than the player can play, so each kind is here with what the
 * player has to do with it: play it or say why not.
 */
object SongKinds {
    const val RATE = 48_000

    /**
     * The length of the songs that the tests make. The largest one stays below one megabyte, which
     * the player loads in one piece. The recordings are longer.
     */
    const val MILLIS = 600

    /** The rate of the files whose description of the samples has room for more than 65,535 Hz. */
    private const val HIGH_RATE = 96_000
    private const val FRAMES = RATE * MILLIS / 1_000

    /** The length of the recordings. */
    private const val RECORDED = 1_500L
    private const val FLAC = "audio/flac"
    private const val ALAC = "audio/alac"
    private const val QUICK_TIME = "qt  "
    private const val MP4 = "M4A "

    fun sample(index: Int): Double = sin(index / 2 * 2 * PI * 440 / RATE) * .4

    private val byte = Pcm(8)

    /** Samples of 8 bits with a sign, which the player library takes for ones without. */
    private val signedByte = Pcm(8, signed = true)
    private val whole = listOf(16, 24, 32).flatMap { listOf(Pcm(it), Pcm(it, big = true)) }
    private val floating = listOf(32, 64).flatMap {
        listOf(Pcm(it, floating = true), Pcm(it, floating = true, big = true))
    }

    /** Whole numbers without a sign of more than 8 bits, which the reader takes for signed ones. */
    private val unsigned = listOf(16, 24, 32).map { Pcm(it, signed = false) }

    private fun Pcm.packets(rate: Int = RATE) =
        SongContainers.samples(this, rate, rate * MILLIS / 1_000, ::sample)

    private fun numbers(bits: Int): (Int) -> Int = { (sample(it) * (1L shl (bits - 1))).toInt() }

    private fun flacFile(bits: Int) = SongFiles.flac(bits, RATE, FRAMES, numbers(bits))

    private fun wavFile(type: Int, pcm: Pcm) =
        SongFiles.wav(type, pcm.bits, RATE, pcm.bytes(FRAMES * 2, ::sample))

    val wav: List<SongKind> = (listOf(byte) + (whole + floating).filterNot { it.big }).map { pcm ->
        SongKind("WAV, $pcm", "wav", pcm) { wavFile(if (pcm.floating) 3 else 1, pcm) }
    } + listOf(6 to "alaw", 7 to "mlaw").map { (type, law) ->
        SongKind("WAV, $law", "wav", codec = "audio/g711-$law", bits = 8) { wavFile(type, byte) }
    } + SongKind("WAV, MP3", "wav", readable = false) { wavFile(85, byte) }

    val flac: List<SongKind> = listOf(16, 24, 32).map { bits ->
        SongKind("FLAC, $bits-bit", "flac", codec = FLAC, bits = bits) { flacFile(bits) }
    } + SongKind("FLAC, 32-bit in every block", "flac", codec = FLAC, bits = 32) {
        SongFiles.flac(32, RATE, FRAMES, 7, numbers(32))
    }

    /** Files of QuickTime. The first two forms of a description name the samples by its type. */
    val quickTime: List<SongKind> = listOf(
        "sowt" to whole[0],
        "twos" to whole[1],
        "in24" to whole[2],
        "in24" to whole[3],
        "in32" to whole[4],
        "in32" to whole[5],
        "fl32" to floating[0],
        "fl32" to floating[1],
        "fl64" to floating[2],
        "fl64" to floating[3],
        "raw " to byte,
        "sowt" to signedByte,
        "twos" to signedByte
    ).map { (type, pcm) ->
        val name = "M4A of QuickTime, $type, $pcm"
        SongKind(name, "m4a", pcm, readable = pcm.bits > 8) {
            val entry = SongContainers.quickTimeEntry(type, pcm, RATE)
            SongContainers.mp4(QUICK_TIME, entry, RATE, pcm.packets(), pcm.bits / 4)
        }
    } + (listOf(byte, signedByte) + whole + floating + unsigned).map { pcm ->
        val name = "M4A of QuickTime, lpcm, $pcm"
        val readable = pcm !== signedByte && pcm !in unsigned
        SongKind(name, "m4a", pcm, rate = HIGH_RATE, readable = readable) {
            val entry = SongContainers.quickTimeLongEntry(pcm, HIGH_RATE)
            SongContainers.mp4(QUICK_TIME, entry, HIGH_RATE, pcm.packets(HIGH_RATE), pcm.bits / 4)
        }
    }

    val mp4: List<SongKind> = (whole + floating).map { pcm ->
        SongKind("M4A, $pcm", "m4a", pcm) {
            val entry = SongContainers.mp4Entry(pcm, RATE)
            SongContainers.mp4(MP4, entry, RATE, pcm.packets(), pcm.bits / 4)
        }
    } + listOf(16, 24).flatMap { bits ->
        listOf(
            SongKind("M4A, FLAC, $bits-bit", "m4a", codec = FLAC, bits = bits) {
                val (info, song) = SongContainers.flac(flacFile(bits))
                val config = Mp4Boxes.full("dfLa", 0, info)
                val entry = Mp4Boxes.soundEntry("fLaC", 2, bits, RATE, config)
                SongContainers.mp4(MP4, entry, RATE, song)
            },
            SongKind("M4A, ALAC, $bits-bit", "m4a", codec = ALAC, bits = bits, rate = HIGH_RATE) {
                val frames = HIGH_RATE * MILLIS / 1_000
                val (info, song) = SongContainers.alac(bits, HIGH_RATE, frames, ::sample)
                val config = Mp4Boxes.full("alac", 0, info)
                val entry = Mp4Boxes.soundEntry("alac", 2, bits, HIGH_RATE, config)
                SongContainers.mp4(MP4, entry, HIGH_RATE, song)
            }
        )
    } + SongKind("M4A, AAC", "m4a", codec = "audio/mp4a-latm", rate = 44_100, millis = RECORDED) {
        it("table-aac.m4a")
    }

    val matroska: List<SongKind> =
        (listOf(byte) + whole + floating.filterNot { it.big }).map { pcm ->
            val codec = when {
                pcm.floating -> "A_PCM/FLOAT/IEEE"
                pcm.big -> "A_PCM/INT/BIG"
                else -> "A_PCM/INT/LIT"
            }
            SongKind("MKA, $pcm", "mka", pcm) {
                SongContainers.mka(codec, pcm.bits, RATE, pcm.packets())
            }
        } + listOf(
            SongKind("MKA, FLAC", "mka", codec = FLAC, bits = 16) {
                val (info, song) = SongContainers.flac(flacFile(16))
                SongContainers.mka("A_FLAC", 16, RATE, song, "fLaC".toByteArray() + info)
            },
            SongKind("MKA, ALAC", "mka", codec = ALAC, bits = 16) {
                val (info, song) = SongContainers.alac(16, RATE, FRAMES, ::sample)
                SongContainers.mka("A_ALAC", 16, RATE, song, info)
            },
            SongKind("MKA, WavPack", "mka", readable = false) {
                SongContainers.mka("A_WAVPACK4", 16, RATE, whole[0].packets())
            }
        )

    /** The same bytes for every 20 or 24 ms of a song, which are silence in these formats. */
    private fun repeated(millis: Int, vararg start: Int, size: Int = start.size): ByteArray {
        val block = ByteArray(size).also {
            start.forEachIndexed { at, byte -> it[at] = byte.toByte() }
        }
        return (0 until MILLIS / millis).fold(ByteArray(0)) { all, _ -> all + block }
    }

    val others: List<SongKind> = listOf(
        SongKind("OGG, FLAC", "oga", codec = FLAC, bits = 16) {
            val (info, song) = SongContainers.flac(flacFile(16))
            SongContainers.oggFlac(info, song)
        },
        SongKind("OGG, Opus", "ogg", codec = "audio/opus", millis = RECORDED) {
            it("table-opus.ogg")
        },
        SongKind("MP3", "mp3", codec = "audio/mpeg", rate = 44_100, millis = RECORDED) {
            it("table-mp3.mp3")
        },
        SongKind("MP2", "mp2", codec = "audio/mpeg-L2") {
            repeated(24, 0xFF, 0xFD, 0xA4, 0x00, size = 576)
        },
        SongKind("AMR", "amr", codec = "audio/3gpp", rate = 8_000) {
            "#!AMR\n".toByteArray() + repeated(20, 0x3C, size = 32)
        },
        SongKind("MIDI", "mid", readable = false) {
            val notes =
                byteArrayOf(0, 0x90.toByte(), 69, 64, 0x83.toByte(), 0x60, 0x80.toByte(), 69)
            val track = notes + byteArrayOf(64, 0, 0xFF.toByte(), 0x2F, 0)
            "MThd".toByteArray() + Mp4Boxes.ints(6) + Mp4Boxes.shorts(0, 1, 480) +
                "MTrk".toByteArray() + Mp4Boxes.ints(track.size) + track
        }
    )

    val all: List<SongKind> = wav + flac + quickTime + mp4 + matroska + others
}
