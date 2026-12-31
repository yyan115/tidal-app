package io.github.yyan115.opentune.core

import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The box udta with the tags of a song in the description of a fragmented MP4 file. */
class Mp4TagsTest {
    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val size = 8 + parts.sumOf { it.size }
        val head = ByteBuffer.allocate(8).putInt(size)
            .put(type.toByteArray(Charsets.ISO_8859_1)).array()
        return parts.fold(head) { all, part -> all + part }
    }

    private val header = box("ftyp", ByteArray(8))
    private val inside = box("mvhd", ByteArray(20)) + box("trak", ByteArray(12))
    private val description = header + box("moov", inside)
    private val tags = mapOf("TITLE" to "Night", "ARTIST" to "Ä", "ALBUM" to "Drive")

    private fun entry(name: String, kind: Int, value: ByteArray) = box(
        name,
        box("data", ByteBuffer.allocate(8).putInt(kind).putInt(0).array(), value)
    )

    private fun udta(vararg entries: ByteArray) = box(
        "udta",
        box(
            "meta",
            ByteArray(4),
            box("hdlr", ByteArray(8), "mdirappl".toByteArray(), ByteArray(9)),
            box("ilst", *entries)
        )
    )

    @Test fun theTagsStandAtTheEndOfTheMovieBoxAndTheRestStays() {
        val cover = FlacMp4.Picture("image/png", byteArrayOf(1, 2, 3))
        val tagged = Mp4Tags.tagged(description, tags + ("TRACKNUMBER" to "7"), cover)
        val number = byteArrayOf(0, 0, 0, 7, 0, 0, 0, 0)
        val added = udta(
            entry("©nam", 1, "Night".toByteArray()),
            entry("©ART", 1, "Ä".toByteArray()),
            entry("©alb", 1, "Drive".toByteArray()),
            entry("trkn", 0, number),
            entry("covr", 14, cover.data)
        )
        assertArrayEquals(header + box("moov", inside, added), tagged)
    }

    // ffmpeg and others leave a list with their own name in the description.
    @Test fun whatTheDescriptionHoldsAlreadyIsKeptAndOnlyTheRestIsAdded() {
        val tool = entry("©too", 1, "Lavf".toByteArray())
        val own = entry("©nam", 1, "Own title".toByteArray())
        val added = arrayOf(
            entry("©ART", 1, "Ä".toByteArray()),
            entry("©alb", 1, "Drive".toByteArray())
        )
        assertArrayEquals(
            header + box("moov", inside, udta(tool, own, *added)),
            Mp4Tags.tagged(header + box("moov", inside, udta(tool, own)), tags, null)
        )
        val name = box("name", ByteArray(5))
        val full = udta(
            entry("©nam", 1, "Night".toByteArray()),
            entry("©ART", 1, "Ä".toByteArray()),
            entry("©alb", 1, "Drive".toByteArray())
        )
        val meta = full.copyOfRange(8, full.size)
        assertArrayEquals(
            header + box("moov", inside, box("udta", name, meta)),
            Mp4Tags.tagged(header + box("moov", inside, box("udta", name)), tags, null)
        )
    }

    @Test fun aJpegCoverIsNamedAsOneAndABoxBehindTheMovieStays() {
        val behind = box("free", ByteArray(3))
        val cover = FlacMp4.Picture("image/jpeg", byteArrayOf(9))
        assertArrayEquals(
            header + box("moov", inside, udta(entry("covr", 13, cover.data))) + behind,
            Mp4Tags.tagged(description + behind, emptyMap(), cover)
        )
    }

    @Test fun aNumberThatTheBoxCannotHoldIsLeftOut() {
        for (number in listOf("0", "65536", "-1", "x")) {
            assertNull(number, Mp4Tags.tagged(description, mapOf("TRACKNUMBER" to number), null))
        }
        for (number in listOf("1", "65535")) {
            assertNotNull(number, Mp4Tags.tagged(description, mapOf("TRACKNUMBER" to number), null))
        }
    }

    @Test fun bytesThatAreNoSuchDescriptionAreLeftAsTheyAre() {
        val wrong = listOf(
            "nothing" to ByteArray(0),
            "no movie" to header,
            "two movies" to description + box("moov", inside),
            "tagged already" to header + box(
                "moov",
                inside,
                udta(
                    entry("©nam", 1, ByteArray(1)),
                    entry("©ART", 1, ByteArray(1)),
                    entry("©alb", 1, ByteArray(1))
                )
            ),
            "a box of tags that is no box" to
                header + box("moov", inside, box("udta", ByteArray(4))),
            "a box cut short" to description.copyOf(description.size - 1),
            "a tail" to description + ByteArray(3),
            "no length" to header + byteArrayOf(0, 0, 0, 0) + "moov".toByteArray(),
            "a long length" to header + byteArrayOf(0, 0, 0, 1) + "moov".toByteArray(),
            "a box past the movie" to header + box("moov", byteArrayOf(0, 0, 0, 99, 1, 2, 3, 4))
        )
        assertEquals(
            emptyList<String>(),
            wrong.filter { Mp4Tags.tagged(it.second, tags, null) != null }.map { it.first }
        )
    }

    @Test fun anyBytesEndInAnAnswer() {
        val random = Random(184)
        repeat(20_000) {
            val bytes = description.copyOf()
            repeat(1 + random.nextInt(4)) {
                bytes[random.nextInt(bytes.size)] = random.nextInt().toByte()
            }
            val tagged = Mp4Tags.tagged(bytes, tags, null)
            if (tagged != null) assert(tagged.size > bytes.size)
        }
    }
}
