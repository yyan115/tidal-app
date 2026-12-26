package io.github.yyan115.opentune

import androidx.media3.common.C
import io.github.yyan115.opentune.SoundCheck.Start
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The comparison of the sound at the device finds every kind of fault and names the first sample
 * that is wrong. A comparison that says nothing about a fault would let it pass for ever.
 */
class SoundCheckTest {
    private val rate = 48_000
    private val lead = rate / 50 * 2

    private fun song(bits: Int, seed: Int = 1) =
        KnownSong.madeUp("song $seed", bits, rate, 6_000, seed)

    /** The bytes of whole numbers of 32 bits in [encoding]. */
    private fun bytes(samples: List<Long>, encoding: Int): ByteArray {
        val out = ByteArrayOutputStream()
        for (sample in samples) {
            val (value, width) = when (encoding) {
                C.ENCODING_PCM_16BIT -> (sample shr 16) to 2
                C.ENCODING_PCM_24BIT -> (sample shr 8) to 3
                C.ENCODING_PCM_32BIT -> sample to 4
                else -> (sample / 2_147_483_648f).toRawBits().toLong() to 4
            }
            repeat(width) { out.write((value shr (8 * it)).toInt()) }
        }
        return out.toByteArray()
    }

    private fun samples(song: KnownSong) =
        List(song.samples) { song.sample(it).toLong() shl (32 - song.bits) }

    private fun difference(
        samples: List<Long>,
        encoding: Int,
        songs: List<KnownSong>,
        start: Start = Start.SILENCE,
        rate: Int = this.rate
    ) = SoundCheck.difference(TakenSound(bytes(samples, encoding), encoding, rate), songs, start)

    private val silence = List(lead) { 0L }

    @Test fun aSongThatArrivesWholeInAnyEncodingThatHoldsItIsRight() {
        val encodings = mapOf(
            16 to listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT),
            24 to listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
        )
        for ((bits, all) in encodings) {
            val songs = listOf(song(bits, 1), song(bits, 2))
            for (encoding in all) {
                val sound = silence + songs.flatMap(::samples)
                assertNull("$bits bits as $encoding", difference(sound, encoding, songs))
            }
        }
    }

    @Test fun theFirstSampleThatDiffersIsNamed() {
        val song = song(24)
        val good = silence + samples(song)
        val changed = good.toMutableList().also { it[lead + 5_001] += 256L }
        assertEquals(
            "The first wrong one is sample 5001 of 12000 of song 1 (right, at 52 ms). It is " +
                "${song.sample(5_001)} in the song, and Android got ${song.sample(5_001) + 1}.",
            difference(changed, C.ENCODING_PCM_24BIT, listOf(song))
        )
    }

    @Test fun everyKindOfFaultIsFound() {
        val song = song(24)
        val next = song(24, 2)
        val sound = samples(song)
        val good = silence + sound
        // The low 8 bits of the first sample are not zero, so a cut to 16 bits shows there.
        val cut = good.map { it shr 16 shl 16 }
        val faults = mapOf(
            "a dropped last buffer" to (good.dropLast(960) to "missing one is sample 11040 of"),
            "a cut to 16 bits" to (cut to "wrong one is sample 0 of"),
            "a sample left out" to (
                good.filterIndexed { at, _ -> at != lead + 70 } to
                    "wrong one is sample 70 of"
                ),
            "a sample sent twice" to (
                silence + sound.take(71) + sound.drop(70) to
                    "wrong one is sample 71 of"
                ),
            "a short silence" to (good.drop(2) to "no silence. Sample ${lead - 2} is"),
            "no sound at all" to (emptyList<Long>() to "missing one is sample 0 of"),
            "sound after the end" to (good + 0L to "1 samples follow the end of song 1")
        )
        for ((name, fault) in faults) {
            val found = difference(fault.first, C.ENCODING_PCM_32BIT, listOf(song)).orEmpty()
            assertEquals("$name: $found", true, fault.second in found)
        }
        val gap = good + listOf(0L, 0L) + samples(next)
        val found = difference(gap, C.ENCODING_PCM_32BIT, listOf(song, next)).orEmpty()
        assertEquals("a gap: $found", true, "sample 0 of 12000 of song 2" in found)
        val rate = difference(good, C.ENCODING_PCM_32BIT, listOf(song), rate = 44_100)
        assertEquals("song 1 has 48000 Hz, and the output runs at 44100 Hz.", rate)
    }

    @Test fun aFadeMayOnlyMakeTheFirst20MsQuieter() {
        val song = song(16)
        val sound = samples(song)
        val faded = sound.mapIndexed { at, value ->
            if (at < lead) (value shr 16) * (at / 2) / (lead / 2) shl 16 else value
        }
        fun found(samples: List<Long>) =
            difference(samples, C.ENCODING_PCM_16BIT, listOf(song), Start.FADE)
        assertNull(found(faded))
        assertNull("A song without a fade is right as well", found(sound))
        val louder = faded.toMutableList().also { it[40] = -it[40] }
        assertEquals(true, "wrong one is sample 40 of" in found(louder).orEmpty())
        val longer = faded.toMutableList().also { it[lead] = it[lead] / 2 }
        assertEquals(true, "wrong one is sample $lead of" in found(longer).orEmpty())
    }

    @Test fun aMadeUpSongUsesTheWholeRangeAndEveryBit() {
        for (bits in listOf(16, 24)) {
            val song = song(bits)
            val samples = List(song.samples, song.sample)
            assertEquals((1 shl (bits - 1)) - 1, samples.max())
            assertEquals(-(1 shl (bits - 1)), samples.last())
            for (bit in 0 until bits) {
                assertEquals("Bit $bit", 2, samples.map { it shr bit and 1 }.distinct().size)
            }
        }
    }
}
