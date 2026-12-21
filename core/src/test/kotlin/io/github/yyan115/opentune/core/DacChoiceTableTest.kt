package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Which format of a USB DAC carries a song without a change: every song format against every list
 * of formats that a DAC offers, one test for each pair. A DAC holds a song when it has the rate and
 * the channels of the song in a depth that is at least the depth of the song, and the narrowest
 * such depth is taken.
 */
@RunWith(Parameterized::class)
class DacChoiceTableTest(private val dac: DacTable.Dac, private val song: DacTable.Song) {
    @Test fun theDacHoldsTheSongInTheExpectedFormatOrNotAtAll() {
        assertEquals(
            "$dac with $song",
            DacTable.expected(dac, song),
            DacChoice.choose(dac.offered, song.rate, song.channels, song.bits)
        )
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} / {1}")
        fun rows(): List<Array<Any>> = DacTable.rows()
    }
}
