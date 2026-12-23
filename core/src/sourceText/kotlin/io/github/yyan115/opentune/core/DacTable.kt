package io.github.yyan115.opentune.core

/**
 * The song formats, the lists of formats that a USB DAC offers, and the format that each DAC gives
 * to each song. The tests of the rule and of the output that follows it read the same table.
 */
object DacTable {
    const val MONO = 4
    const val STEREO = 12
    val rates = listOf(44_100, 48_000, 96_000, 192_000)

    data class Dac(val name: String, val offered: List<DacFormat>) {
        override fun toString() = name
    }

    data class Song(val rate: Int, val bits: Int, val channels: Int) {
        override fun toString() =
            "${rate / 1000.0} kHz, $bits-bit, ${if (channels == MONO) "mono" else "stereo"}"
    }

    private fun format(rate: Int, bits: Int, channels: Int) = DacFormat(rate, bits, channels)

    private fun everyRate(bits: Int, channels: Int) = rates.map { format(it, bits, channels) }

    val dacs = listOf(
        Dac("offers nothing", emptyList()),
        Dac("16-bit 44.1 stereo", listOf(format(44_100, 16, STEREO))),
        Dac("16-bit every rate stereo", everyRate(16, STEREO)),
        Dac("24-bit 96 stereo", listOf(format(96_000, 24, STEREO))),
        Dac("24-bit every rate stereo", everyRate(24, STEREO)),
        Dac("32-bit every rate stereo", everyRate(32, STEREO)),
        Dac("16 24 32-bit 48 stereo", listOf(16, 24, 32).map { format(48_000, it, STEREO) }),
        Dac("16-bit every rate mono", everyRate(16, MONO)),
        Dac(
            "24-bit 96 mono and 16-bit 96 stereo",
            listOf(format(96_000, 24, MONO), format(96_000, 16, STEREO))
        )
    )

    val songs = rates.flatMap { rate ->
        listOf(16, 24).flatMap { bits -> listOf(MONO, STEREO).map { Song(rate, bits, it) } }
    }

    /** What each DAC gives for each song. A song that is not named is refused. */
    private val gives: Map<String, Map<Song, DacFormat>> = mapOf(
        "offers nothing" to emptyMap(),
        "16-bit 44.1 stereo" to mapOf(Song(44_100, 16, STEREO) to format(44_100, 16, STEREO)),
        "16-bit every rate stereo" to rates.associate {
            Song(it, 16, STEREO) to format(it, 16, STEREO)
        },
        "24-bit 96 stereo" to mapOf(
            Song(96_000, 16, STEREO) to format(96_000, 24, STEREO),
            Song(96_000, 24, STEREO) to format(96_000, 24, STEREO)
        ),
        "24-bit every rate stereo" to rates.flatMap {
            listOf(
                Song(it, 16, STEREO) to format(it, 24, STEREO),
                Song(it, 24, STEREO) to format(it, 24, STEREO)
            )
        }.toMap(),
        "32-bit every rate stereo" to rates.flatMap {
            listOf(
                Song(it, 16, STEREO) to format(it, 32, STEREO),
                Song(it, 24, STEREO) to format(it, 32, STEREO)
            )
        }.toMap(),
        "16 24 32-bit 48 stereo" to mapOf(
            Song(48_000, 16, STEREO) to format(48_000, 16, STEREO),
            Song(48_000, 24, STEREO) to format(48_000, 24, STEREO)
        ),
        "16-bit every rate mono" to rates.associate {
            Song(it, 16, MONO) to format(it, 16, MONO)
        },
        "24-bit 96 mono and 16-bit 96 stereo" to mapOf(
            Song(96_000, 16, STEREO) to format(96_000, 16, STEREO),
            Song(96_000, 16, MONO) to format(96_000, 24, MONO),
            Song(96_000, 24, MONO) to format(96_000, 24, MONO)
        )
    )

    /** The format that [dac] gives to [song], or null when it has none that holds the song. */
    fun expected(dac: Dac, song: Song): DacFormat? = gives.getValue(dac.name)[song]

    /** Every DAC with every song, as the rows of a parameterized test. */
    fun rows(): List<Array<Any>> = dacs.flatMap { dac -> songs.map { arrayOf<Any>(dac, it) } }
}
