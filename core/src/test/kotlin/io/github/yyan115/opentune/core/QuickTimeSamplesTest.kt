package io.github.yyan115.opentune.core

import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The descriptions of samples in files of QuickTime, byte by byte: what each one becomes, and which
 * ones stay as they are.
 */
class QuickTimeSamplesTest {
    private fun box(name: String, vararg parts: ByteArray): ByteArray {
        val size = 8 + parts.sumOf { it.size }
        val whole = ByteBuffer.allocate(size).putInt(size).put(name.toByteArray())
        parts.forEach(whole::put)
        return whole.array()
    }

    private fun shorts(vararg values: Int) = ByteBuffer.allocate(values.size * 2).apply {
        values.forEach { putShort(it.toShort()) }
    }.array()

    private fun ints(vararg values: Int) =
        ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()

    /** A description of two channels. [more] is what follows the part that every form has. */
    private fun entry(type: String, version: Int, bits: Int, vararg more: ByteArray) = box(
        type,
        ByteArray(6) + shorts(1, version, 0, 0, 0, 2, bits, 0, 0) + ints(48_000 shl 16),
        *more
    )

    private fun order(value: Int) = box("enda", shorts(value))

    /** A description of the second form, with the numbers that this form adds. */
    private fun second(type: String, vararg boxes: ByteArray) =
        entry(type, 1, 16, ints(1, 3, 6, 2), *boxes)

    /** A description of the third form. */
    private fun third(
        bits: Int,
        flags: Int,
        packet: Int = 2 * bits / 8,
        version: Int = 2,
        channels: Int = 2
    ) = box(
        "lpcm",
        ByteArray(6) + shorts(1, version, 0, 0, 0, 3, 16, -2, 0) + ints(0x00010000, 72),
        ByteArray(8),
        ints(channels, 0x7F000000, bits, flags, packet, 1)
    )

    private fun list(vararg entries: ByteArray) =
        ints(0, entries.size) + entries.fold(ByteArray(0), ByteArray::plus)

    private fun translated(vararg entries: ByteArray): ByteArray =
        list(*entries).also { QuickTimeSamples.translate(it, 0, it.size) }

    /** The description that MP4 has for the same samples, in the length of the second form. */
    private fun mp4(type: String, bits: Int, little: Boolean, vararg boxes: ByteArray) = entry(
        type,
        0,
        16,
        box("pcmC", ByteArray(4), byteArrayOf(if (little) 1 else 0, bits.toByte(), 0, 0)),
        *boxes
    )

    @Test fun samplesOfMoreThan16BitsGetTheDescriptionOfMp4() {
        val types = mapOf(
            "in24" to ("ipcm" to 24),
            "in32" to ("ipcm" to 32),
            "fl32" to ("fpcm" to 32),
            "fl64" to ("fpcm" to 64)
        )
        for ((type, words) in types) {
            val (name, bits) = words
            val places = listOf<(ByteArray) -> ByteArray>({ it }, { box("wave", box("frma"), it) })
            for (place in places) {
                for (value in listOf(0, 1)) {
                    val boxes = place(order(value))
                    assertArrayEquals(
                        "$type with the order $value",
                        list(mp4(name, bits, value == 1, boxes)),
                        translated(second(type, boxes))
                    )
                }
            }
            // Without a box for the order the first byte is the first one of the sample.
            assertArrayEquals(type, list(mp4(name, bits, false)), translated(second(type)))
        }
    }

    @Test fun aDescriptionWithoutRoomForTheBoxStaysAsItIs() {
        val short = second("in24").copyOf(51).also { it[3] = 51 }
        for (entry in listOf(entry("in24", 0, 16, ByteArray(16)), entry("fl32", 1, 16), short)) {
            assertArrayEquals(list(entry), translated(entry))
        }
    }

    /** Lists that end in the middle of something, one byte before it is whole and where it is. */
    @Test fun aBoxCountsOnlyWhenAllOfItIsThere() {
        // The part that every form has, which holds the size of a sample.
        val first = entry("twos", 0, 8)
        assertEquals("NONE", String(translated(first), 12, 4))
        val cut = first.copyOf(35).also { it[3] = 35 }
        assertEquals("twos", String(translated(cut), 12, 4))
        // The two bytes of the order.
        val order = order(1).copyOf(9).also { it[3] = 9 }
        assertArrayEquals(
            list(mp4("ipcm", 24, false, order)),
            translated(second("in24", order))
        )
        // A box that is shorter than its own size and name ends the list.
        for (size in listOf(0, 7, 8)) {
            val broken = ints(size, 0)
            val read = translated(broken, first)
            assertEquals("Size $size", if (size == 8) "NONE" else "twos", String(read, 20, 4))
        }
    }

    @Test fun samplesOf8BitsWithASignGetATypeThatNoReaderTakes() {
        for (type in listOf("sowt", "twos")) {
            for (version in listOf(0, 1)) {
                val more = ByteArray(16 * version)
                assertArrayEquals(
                    list(entry("NONE", version, 8, more)),
                    translated(entry(type, version, 8, more))
                )
                assertArrayEquals(
                    list(entry(type, version, 16, more)),
                    translated(entry(type, version, 16, more))
                )
            }
        }
    }

    // Fixes: Noise when playing M4A files with uncompressed audio without a sign
    @Test fun samplesWithoutASignOfMoreThan8BitsGetATypeThatNoReaderTakes() {
        for (bits in listOf(16, 24, 32)) {
            assertEquals("$bits bits", "NONE", String(translated(third(bits, 8)), 12, 4))
        }
    }

    // Fixes the kind (table): Noise when playing M4A files with uncompressed audio without a sign
    @Test fun theThirdFormStaysWhenTheReaderKnowsItsSamples() {
        val known = listOf(8 to 0, 16 to 4, 24 to 4, 32 to 4, 32 to 1, 64 to 1)
        for (big in listOf(0, 2)) {
            for (bits in listOf(8, 12, 16, 20, 24, 32, 64)) {
                for (kind in listOf(0, 1, 4)) {
                    val expected = bits to kind in known
                    val entry = third(bits, kind or big or 8)
                    val name = String(translated(entry), 12, 4)
                    val what = "$bits bits with the flags ${kind or big or 8}"
                    assertEquals(what, if (expected) "lpcm" else "NONE", name)
                }
            }
        }
    }

    @Test fun theThirdFormStaysOnlyWhenTheSamplesFollowEachOther() {
        fun name(entry: ByteArray) = String(translated(entry), 12, 4)
        assertEquals("Samples in four bytes each", "NONE", name(third(24, 4, packet = 8)))
        assertEquals("No size given", "lpcm", name(third(24, 4, packet = 0)))
        assertEquals("Six channels", "lpcm", name(third(24, 4, packet = 18, channels = 6)))
        assertEquals("Each channel apart", "NONE", name(third(24, 4 or 32)))
        assertEquals("Another form", "lpcm", name(third(20, 4, version = 1)))
        val cut = third(20, 4).copyOf(71).also { it[3] = 71 }
        assertEquals("Too short for the form", "lpcm", name(cut))
    }

    @Test fun everyDescriptionOfAListIsRead() {
        val aac = entry("mp4a", 0, 16, box("esds", ByteArray(20)))
        assertArrayEquals(
            list(aac, mp4("fpcm", 32, true, order(1)), entry("NONE", 0, 8), aac),
            translated(aac, second("fl32", order(1)), entry("twos", 0, 8), aac)
        )
    }

    @Test fun onlyTheGivenPartOfTheDataChanges() {
        val list = list(second("in24", order(1)))
        val data = list + list + list
        QuickTimeSamples.translate(data, list.size, 2 * list.size)
        assertArrayEquals(list + list(mp4("ipcm", 24, true, order(1))) + list, data)
        for ((from, to) in listOf(-1 to 20, 0 to list.size + 1)) {
            val whole = list.copyOf()
            QuickTimeSamples.translate(whole, from, to)
            assertArrayEquals(list, whole)
        }
    }

    /** Damaged lists: the length stays, and nothing is read or written outside of the list. */
    @Test fun aDamagedListNeverFails() {
        val random = Random(7)
        val whole = list(second("fl64", box("wave", order(1))), third(20, 4), entry("twos", 0, 8))
        for (round in 0 until 20_000) {
            val data = whole.copyOf(random.nextInt(whole.size + 1))
            repeat(random.nextInt(4)) {
                if (data.isNotEmpty()) data[random.nextInt(data.size)] = random.nextInt().toByte()
            }
            QuickTimeSamples.translate(data, 0, data.size)
        }
        for (length in 0..whole.size) QuickTimeSamples.translate(whole.copyOf(), 0, length)
    }
}
