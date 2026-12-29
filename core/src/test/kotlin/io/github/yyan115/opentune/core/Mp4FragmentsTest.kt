package io.github.yyan115.opentune.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The segments of fragmented MP4 files, and the index of them. */
class Mp4FragmentsTest {
    private fun ints(vararg values: Long): ByteArray = ByteBuffer.allocate(values.size * 4).apply {
        values.forEach { putInt(it.toInt()) }
    }.array()

    private fun long(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val size = 8 + parts.sumOf { it.size }
        val whole = ByteBuffer.allocate(size).putInt(size).put(type.toByteArray(Charsets.US_ASCII))
        parts.forEach(whole::put)
        return whole.array()
    }

    private fun full(type: String, version: Int, flags: Int, vararg parts: ByteArray) =
        box(type, ints((version.toLong() shl 24) or flags.toLong()), *parts)

    private fun track(id: Long, handler: String) = box(
        "trak",
        full("tkhd", 0, 3, ints(0, 0, id, 0, 0)),
        box(
            "mdia",
            full("mdhd", 0, 0, ints(0, 0, 44_100, 0, 0)),
            full("hdlr", 0, 0, ints(0), handler.toByteArray(), ByteArray(13))
        )
    )

    private fun initialization(
        handler: String = "soun",
        tracks: Int = 1,
        usual: Long = 0,
        extends: Boolean = true,
        more: ByteArray = ByteArray(0)
    ): ByteArray {
        val defaults = if (extends) {
            box("mvex", full("trex", 0, 0, ints(1, 1, usual, 0, 0)))
        } else {
            ByteArray(0)
        }
        val movie = (1..tracks).map { track(it.toLong(), handler) }.reduce(ByteArray::plus)
        return box("ftyp", "iso6".toByteArray(), ints(0)) + box("moov", movie, defaults) + more
    }

    /**
     * A segment of samples of [usual] steps each, or of the lengths [samples], whose first one is
     * at [time]. A time of null leaves out the box that gives it.
     */
    private fun segment(
        time: Long?,
        usual: Long? = 1_024,
        samples: List<Long>? = null,
        count: Long = 4,
        version: Int = 1,
        audio: Int = 30
    ): ByteArray {
        val header = if (usual == null) {
            full("tfhd", 0, 0x020000, ints(1))
        } else {
            full("tfhd", 0, 0x020008, ints(1, usual))
        }
        val start = time?.let {
            full("tfdt", version, 0, if (version == 1) long(it) else ints(it))
        } ?: ByteArray(0)
        val run = if (samples == null) {
            full("trun", 0, 0x000001, ints(count, 0))
        } else {
            val listed = ints(*samples.flatMap { listOf(it, 9L) }.toLongArray())
            full("trun", 0, 0x000301, ints(samples.size.toLong(), 0), listed)
        }
        val fragment = box("moof", full("mfhd", 0, 0, ints(1)), box("traf", header, start, run))
        return fragment + box("mdat", ByteArray(audio) { it.toByte() })
    }

    private val three = listOf(segment(0), segment(4_096), segment(8_192, count = 1, audio = 7))

    private fun read(file: ByteArray) = Mp4Fragments.read(file.inputStream())

    private fun listed(index: Mp4Fragments.Index?) =
        index?.segments?.map { Triple(it.size.toInt(), it.start, it.duration) }

    private fun expected(vararg segments: Pair<ByteArray, Pair<Long, Long>>) =
        segments.map { Triple(it.first.size, it.second.first, it.second.second) }

    private val whole = expected(
        three[0] to (0L to 4_096L),
        three[1] to (4_096L to 4_096L),
        three[2] to (8_192L to 1_024L)
    )

    private val firstTwo = expected(
        three[0] to (0L to 4_096L),
        three[1] to (4_096L to 4_096L)
    )

    @Test fun theSegmentsOfAFileAreListedWithTheirPlacesAndTimes() {
        val start = initialization()
        val file = start + three.reduce(ByteArray::plus)
        val tables = mapOf<String, Pair<ByteArray, List<Triple<Int, Long, Long>>>>(
            "three, the last one short" to (file to whole),
            "one alone" to (start + three[2] to expected(three[2] to (0L to 1_024L)))
        )
        for ((name, case) in tables) {
            val index = read(case.first)
            assertEquals(name, start.size.toLong(), index?.firstByte)
            assertEquals(name, 44_100L, index?.timescale)
        }
        assertEquals(whole, listed(read(file)))
        assertEquals(listOf(Triple(three[2].size, 8_192L, 1_024L)), listed(read(start + three[2])))
    }

    @Test fun theLengthOfTheSamplesComesFromTheRunTheFragmentOrTheTrack() {
        val cases = mapOf(
            "each sample" to segment(0, usual = null, samples = listOf(10, 20, 30)),
            "the fragment" to segment(0, usual = 15, count = 4),
            "the track" to segment(0, usual = null, count = 6)
        )
        for ((name, segment) in cases) {
            val index = read(initialization(usual = 10) + segment)
            assertEquals(name, 60L, index?.segments?.single()?.duration)
        }
    }

    @Test fun theTimeOfAFragmentHasThirtyTwoOrSixtyFourBits() {
        val late = 0x1_0000_0000L
        val file = initialization() + segment(late) + segment(late + 4_096)
        assertEquals(listOf(late, late + 4_096), read(file)?.segments?.map { it.start })
        val old = initialization() + segment(3_000_000_000, version = 0)
        assertEquals(3_000_000_000, read(old)?.segments?.single()?.start)
    }

    @Test fun boxesBetweenTheSegmentsBelongToTheSegmentBeforeThem() {
        val between = box("styp", "msdh".toByteArray()) + box("free", ByteArray(3))
        val file = initialization() + three[0] + between + three[1] + box("free", ByteArray(5))
        assertEquals(
            listOf(three[0].size + between.size, three[1].size),
            read(file)?.segments?.map { it.size.toInt() }
        )
    }

    @Test fun aFileThatWasCutListsTheSegmentsThatItHoldsAsAWhole() {
        val start = initialization()
        val two = start + three[0] + three[1]
        val last = three[2]
        for (kept in listOf(0, 1, 7, 8, last.size - 8, last.size - 1)) {
            val cut = two + last.copyOf(kept)
            assertEquals("$kept bytes of the last one", firstTwo, listed(read(cut)))
        }
        assertNull("cut in the first segment", read(start + three[0].copyOf(30)))
        assertNull("no segment at all", read(start))
        assertNull("cut in the description", read(start.copyOf(start.size - 1) + three[0]))
        assertNull("nothing", read(ByteArray(0)))
    }

    @Test fun aDamagedBoxEndsTheList() {
        val start = initialization()
        val damaged = mapOf(
            "a size below the header" to ints(3) + "moof".toByteArray(),
            "a size beyond the file" to ints(0x7FFF_FFFF) + "moof".toByteArray(),
            "a huge size of 64 bits" to ints(1) + "moof".toByteArray() + long(Long.MAX_VALUE),
            "a moof without a time" to segment(null),
            "a moof of another track" to box("moof", box("traf", full("tfhd", 0, 0, ints(7)))),
            "a time that goes back" to segment(10),
            "a box of the time without its fields" to box(
                "moof",
                box("traf", full("tfhd", 0, 0, ints(1)), box("tfdt"))
            ),
            "a run that names more samples than it lists" to box(
                "moof",
                box(
                    "traf",
                    full("tfhd", 0, 0, ints(1)),
                    full("tfdt", 1, 0, long(8_192)),
                    full("trun", 0, 0x100, ints(1_000_000))
                )
            ) + box("mdat", ByteArray(4))
        )
        for ((name, fault) in damaged) {
            val file = start + three[0] + three[1] + fault + three[2]
            assertEquals(name, firstTwo, listed(read(file)))
        }
    }

    @Test fun aLastBoxWithoutASizeReachesToTheEndOfTheFile() {
        val last = three[2].copyOf()
        val sound = last.size - 15
        ByteBuffer.wrap(last).putInt(sound, 0)
        val file = initialization() + three[0] + three[1] + last
        assertEquals(whole, listed(read(file)))
    }

    @Test fun filesThatAreNotOneTrackOfSoundInSegmentsAreNotRead() {
        val cases = mapOf(
            "a video" to initialization(handler = "vide"),
            "two tracks" to initialization(tracks = 2),
            "no segments announced" to initialization(extends = false),
            "an index in the file" to initialization(more = box("sidx", ByteArray(24))),
            "no description" to box("ftyp", ByteArray(8))
        )
        for ((name, start) in cases) {
            assertNull(name, read(start + three[0]))
            assertNull(name, Mp4Fragments.track(start.inputStream()))
        }
        assertNotNull(Mp4Fragments.track(initialization().inputStream()))
    }

    /** A stream of a file, which skips past its end without a word. */
    private class Seeking(private val data: ByteArrayInputStream) : FilterInputStream(data) {
        var bytesRead = 0L
        private var past = 0L
        override fun read(): Int = if (past > 0) -1 else super.read().also { bytesRead++ }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            if (past > 0) -1 else super.read(buffer, offset, length).also { bytesRead += it }
        override fun skip(count: Long): Long {
            past += (count - data.available()).coerceAtLeast(0)
            val _ = data.skip(count)
            return count
        }
    }

    @Test fun theSoundOfAFileIsSkippedAndNotRead() {
        val segments = (0 until 8L).map { segment(it * 4_096, audio = 100_000) }
        val file = initialization() + segments.reduce(ByteArray::plus)
        val stream = Seeking(file.inputStream())
        assertEquals(8, Mp4Fragments.read(stream)?.segments?.size)
        assertEquals("less than 2,000 bytes of " + file.size, true, stream.bytesRead < 2_000)
        val cut = Seeking(file.copyOf(file.size - 50_000).inputStream())
        assertEquals(7, Mp4Fragments.read(cut)?.segments?.size)
    }

    @Test fun aStreamThatGivesAFewBytesAtATimeIsReadInTheSameWay() {
        val file = initialization() + three.reduce(ByteArray::plus)
        val slow = object : FilterInputStream(file.inputStream()) {
            override fun read(buffer: ByteArray, offset: Int, length: Int) =
                super.read(buffer, offset, minOf(length, 3))
            override fun skip(count: Long) = 0L
        }
        assertEquals(whole, listed(Mp4Fragments.read(slow)))
    }

    @Test fun aSegmentOfAStreamIsMeasuredWithoutTheIndexThatItMayHave() {
        val track = checkNotNull(Mp4Fragments.track(initialization().inputStream()))
        val named = box("styp", ByteArray(8))
        val own = named + box("sidx", ByteArray(40)) + three[0]
        assertEquals(
            Mp4Fragments.Segment((named.size + three[0].size).toLong(), 0, 4_096),
            Mp4Fragments.segment(track, own.inputStream())
        )
        val copy = ByteArrayOutputStream()
        Mp4Fragments.copyWithoutIndex(own.inputStream(), copy)
        assertArrayEquals(named + three[0], copy.toByteArray())
    }

    @Test fun whatIsNoWholeSegmentIsNotMeasured() {
        val track = checkNotNull(Mp4Fragments.track(initialization().inputStream()))
        val cases = mapOf(
            "nothing" to ByteArray(0),
            "random bytes" to ByteArray(4_000) { (it * 31).toByte() },
            "a fragment without sound" to three[0].copyOf(three[0].size - 38),
            "cut sound" to three[0].copyOf(three[0].size - 1),
            "sound alone" to box("mdat", ByteArray(8))
        )
        for ((name, bytes) in cases) {
            assertNull(name, Mp4Fragments.segment(track, bytes.inputStream()))
        }
        assertThrows(IOException::class.java) {
            Mp4Fragments.copyWithoutIndex(ints(3, 0).inputStream(), ByteArrayOutputStream())
        }
    }

    @Test fun aSegmentOfAStreamHasUpToTenThousandBoxes() {
        val track = checkNotNull(Mp4Fragments.track(initialization().inputStream()))
        fun segment(boxes: Int) = three[0] + ByteArray((boxes - 2) * 8).also { empty ->
            val free = box("free")
            for (at in empty.indices step 8) free.copyInto(empty, at)
        }
        assertNotNull(Mp4Fragments.segment(track, segment(10_000).inputStream()))
        assertNull(Mp4Fragments.segment(track, segment(10_001).inputStream()))
        assertThrows(IOException::class.java) {
            Mp4Fragments.copyWithoutIndex(segment(10_001).inputStream(), ByteArrayOutputStream())
        }
    }

    @Test fun theIndexNamesTheSizeAndTheLengthOfEachSegment() {
        val track = checkNotNull(Mp4Fragments.track(initialization().inputStream()))
        val box = Mp4Fragments.index(
            track,
            listOf(Mp4Fragments.Segment(100, 0, 4_000), Mp4Fragments.Segment(70, 4_096, 1_024))
        )
        val expected = ints(64) + "sidx".toByteArray() +
            ints(0x0100_0000, 1, 44_100) + long(0) + long(0) + ints(2) +
            // The first segment lasts up to the start of the second one.
            ints(100, 4_096, 0x9000_0000) + ints(70, 1_024, 0x9000_0000)
        assertArrayEquals(expected, box)
    }

    @Test fun anIndexIsNotMadeForSegmentsThatItCannotHold() {
        val track = checkNotNull(Mp4Fragments.track(initialization().inputStream()))
        fun index(segments: List<Mp4Fragments.Segment>) = Mp4Fragments.index(track, segments)
        fun many(count: Int) = List(count) { Mp4Fragments.Segment(10, it.toLong(), 1) }
        assertNull("none", index(emptyList()))
        assertNotNull("the most", index(many(65_535)))
        assertNull("one too many", index(many(65_536)))
        assertNotNull(index(listOf(Mp4Fragments.Segment(Int.MAX_VALUE.toLong(), 0, 1))))
        assertNull(index(listOf(Mp4Fragments.Segment(Int.MAX_VALUE + 1L, 0, 1))))
        assertNotNull(index(listOf(Mp4Fragments.Segment(1, 0, 0xFFFF_FFFFL))))
        assertNull(index(listOf(Mp4Fragments.Segment(1, 0, 0x1_0000_0000L))))
        assertNull("times that go back", index(many(2).reversed()))
    }

    @Test fun theMostSegmentsThatAreReadOfAFileAreAHundredThousand() {
        val start = initialization()
        val one = segment(0, audio = 1)
        // The time stands in front of the box trun and the box mdat.
        val time = one.size - 9 - 20 - 8
        val file = ByteArrayOutputStream()
        file.write(start)
        for (number in 0 until 100_001) {
            ByteBuffer.wrap(one).putLong(time, number.toLong())
            file.write(one)
        }
        assertEquals(100_000, read(file.toByteArray())?.segments?.size)
    }

    @Test fun aBoxWithASizeOfSixtyFourBitsIsReadAsAnyOther() {
        val sound = ByteArray(12)
        val long = ints(1) + "mdat".toByteArray() + long(16L + sound.size) + sound
        val fragment = three[0].copyOf(three[0].size - 38)
        val file = initialization() + fragment + long + three[1]
        assertEquals(
            listOf(fragment.size + long.size, three[1].size),
            read(file)?.segments?.map { it.size.toInt() }
        )
    }

    @Test fun theFieldsOfABoxNeedAllOfTheirBytes() {
        fun timed(version: Int, time: ByteArray) = box(
            "moof",
            box(
                "traf",
                full("tfhd", 0, 0x08, ints(1, 1_024)),
                full("tfdt", version, 0, time),
                full("trun", 0, 0, ints(1))
            )
        ) + box("mdat", ByteArray(4))
        val start = initialization()
        assertEquals(1, read(start + timed(0, ints(5)))?.segments?.size)
        assertNull("three bytes of four", read(start + timed(0, ByteArray(3))))
        assertEquals(1, read(start + timed(1, long(5)))?.segments?.size)
        assertNull("seven bytes of eight", read(start + timed(1, ByteArray(7))))
    }

    @Test fun aListOfSamplesHoldsUpToOneMebibyte() {
        // The box trun holds twelve bytes of fields and then eight for each sample.
        val most = ((1 shl 20) - 12) / 8
        fun sizes(count: Int) = segment(0, usual = null, samples = List(count) { 1L })
        val start = initialization()
        assertEquals(most.toLong(), read(start + sizes(most))?.segments?.single()?.duration)
        assertNull(read(start + sizes(most + 1)))
    }

    private fun resource(name: String): InputStream =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("seek/$name"))

    @Test fun theSegmentsOfSoundThatFfmpegWroteAreFound() {
        val lc = checkNotNull(Mp4Fragments.read(resource("aac-lc.m4a").buffered()))
        assertEquals(689L, lc.firstByte)
        assertEquals(listOf(0L, 89_088, 178_176, 267_264, 356_352), lc.segments.map { it.start })
        assertEquals(listOf(81_261L, 81_261, 81_262, 81_261, 39_454), lc.segments.map { it.size })
        val he = checkNotNull(Mp4Fragments.read(resource("aac-he.m4a").buffered()))
        assertEquals(692L, he.firstByte)
        assertEquals(listOf(0L, 90_112, 180_224), he.segments.take(3).map { it.start })
        assertEquals(5, he.segments.size)
    }
}
