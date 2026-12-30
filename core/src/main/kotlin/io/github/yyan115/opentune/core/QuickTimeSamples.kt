package io.github.yyan115.opentune.core

/**
 * The descriptions of samples in a file of QuickTime, put into the words of MP4.
 *
 * QuickTime names samples that are stored as they are by the type of their description, such as
 * fl32 for floating point samples of 32 bits. MP4 has one type for whole numbers, ipcm, and one for
 * floating point, fpcm, with a box pcmC that says the size of a sample and which of its bytes
 * comes first (ISO 23003-5). The reader of the player library knows the words of MP4 and few of
 * QuickTime: it skips the types for more than 16 bits, and it reads samples of 8 bits with a sign
 * as something else, which sounds as noise.
 */
object QuickTimeSamples {
    /** The bits of a sample and whether it is floating point, by the type of the description. */
    private val large = mapOf(
        "in24" to (24 to false),
        "in32" to (32 to false),
        "fl32" to (32 to true),
        "fl64" to (64 to true)
    )

    /** A type that QuickTime has for samples of no known format, and that no reader takes. */
    private const val UNKNOWN = "NONE"

    // The places in a description, counted from its start. The second form has 16 bytes more than
    // the first one, and the third form has another order.
    private const val TYPE = 4
    private const val VERSION = 16
    private const val SAMPLE_BITS = 26
    private const val FIRST_FORM = 36
    private const val SECOND_FORM = 52
    private const val THIRD_FORM = 72

    /**
     * Changes the list of descriptions in [data] between [from] and [to], which is what the box
     * stsd holds. The list keeps its length. Samples that the player library knows stay as they
     * are described, and samples that it would play wrongly get a type that it does not know.
     */
    fun translate(data: ByteArray, from: Int, to: Int) {
        if (from < 0 || to > data.size) return
        // The version of the box and the number of descriptions come first.
        for ((start, end) in boxes(data, from + 8, to)) {
            if (end - start < FIRST_FORM) continue
            val version = data.short(start + VERSION)
            when (val type = data.name(start)) {
                in large -> if (version == 1 && end - start >= SECOND_FORM) {
                    val (bits, floating) = large.getValue(type)
                    describe(data, start, bits, floating, isLittleEndian(data, start, end))
                }

                "sowt", "twos" -> if (data.short(start + SAMPLE_BITS) == 8) {
                    data.put(start + TYPE, UNKNOWN)
                }

                "lpcm" -> if (version == 2 && end - start >= THIRD_FORM && !isKnown(data, start)) {
                    data.put(start + TYPE, UNKNOWN)
                }
            }
        }
    }

    /**
     * Writes a description of MP4. The bytes that only the second form has make room for the box,
     * and the description says that it has the first form.
     */
    private fun describe(
        data: ByteArray,
        start: Int,
        bits: Int,
        floating: Boolean,
        littleEndian: Boolean
    ) {
        data.put(start + TYPE, if (floating) "fpcm" else "ipcm")
        data.fill(0, start + VERSION, start + VERSION + 2)
        val box = start + FIRST_FORM
        data.fill(0, box, start + SECOND_FORM)
        data[box + 3] = (SECOND_FORM - FIRST_FORM).toByte()
        data.put(box + TYPE, "pcmC")
        data[box + 12] = if (littleEndian) 1 else 0
        data[box + 13] = bits.toByte()
    }

    /** The box enda says that the last byte of a sample comes first. Without it the first does. */
    private fun isLittleEndian(data: ByteArray, start: Int, end: Int): Boolean {
        val inside = boxes(data, start + SECOND_FORM, end)
        val wave = inside.filter { data.name(it.first) == "wave" }
            .flatMap { boxes(data, it.first + 8, it.second) }
        return (inside + wave).any { (at, last) ->
            data.name(at) == "enda" && last - at >= 10 && data.short(at + 8) == 1
        }
    }

    /**
     * Whether the player library reads the samples of the third form as they are. It takes whole
     * numbers and floating point samples of the usual sizes that follow each other without a gap.
     * It does not look at the flag of the sign: it reads samples of 8 bits as ones without a sign
     * and larger ones as ones with a sign.
     */
    private fun isKnown(data: ByteArray, start: Int): Boolean {
        val channels = data.int(start + 48)
        val bits = data.int(start + 56)
        val flags = data.int(start + 60)
        val sizes = when {
            flags and FLOATING != 0 -> listOf(32, 64)
            flags and SIGNED != 0 -> listOf(16, 24, 32)
            else -> listOf(8)
        }
        val packet = data.int(start + 64)
        return bits in sizes && flags and APART == 0 &&
            (packet == 0 || packet.toLong() == channels.toLong() * bits / 8)
    }

    private const val FLOATING = 1
    private const val SIGNED = 4

    /** The samples of each channel are stored apart from those of the others. */
    private const val APART = 32

    /** The start and the end of each box from [from] on, up to one that does not fit. */
    private fun boxes(data: ByteArray, from: Int, to: Int): List<Pair<Int, Int>> = buildList {
        var at = from
        while (at <= to - 8) {
            val size = data.int(at)
            if (size < 8 || size > to - at) break
            add(at to at + size)
            at += size
        }
    }

    private fun ByteArray.short(at: Int) =
        ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)

    private fun ByteArray.int(at: Int) = (short(at) shl 16) or short(at + 2)

    private fun ByteArray.name(at: Int) = String(this, at + TYPE, 4, Charsets.ISO_8859_1)

    @IgnorableReturnValue
    private fun ByteArray.put(at: Int, name: String) =
        name.toByteArray(Charsets.ISO_8859_1).copyInto(this, at)
}
