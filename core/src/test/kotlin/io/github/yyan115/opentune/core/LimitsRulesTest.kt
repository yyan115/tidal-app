package io.github.yyan115.opentune.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The limits of the rules that work on numbers: where a value starts to count, tested with
 * nothing, one, the limit itself and one above it.
 */
class LimitsRulesTest {
    private fun track(id: String, ai: Boolean = false) = Track(id, "Title $id", "Artist", ai = ai)

    // The conversion of samples

    private fun pcm(sample: Float, bits: Int): Long {
        val source = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(sample)
        source.flip()
        val target = ByteBuffer.allocate(bits / 8).order(ByteOrder.LITTLE_ENDIAN)
        PcmConversion.floatToInteger(source, target, 1, bits)
        val bytes = target.array()
        var value = if (bytes.last() < 0) -1L else 0L
        for (byte in bytes.reversed()) value = (value shl 8) or (byte.toLong() and 0xFF)
        return value
    }

    @Test fun aFloatSampleOfTwentyFourBitsKeepsItsValueUpToTheLargestNumber() {
        val one = 1f / 8_388_608f
        val largest = 8_388_607f / 8_388_608f
        assertEquals(0L, pcm(0f, 24))
        assertEquals(1L, pcm(one, 24))
        assertEquals(8_388_607L, pcm(largest, 24))
        assertEquals("one above is held at the largest number", 8_388_607L, pcm(1f, 24))
        assertEquals("far above", 8_388_607L, pcm(3f, 24))
        assertEquals(-1L, pcm(-one, 24))
        assertEquals(-8_388_608L, pcm(-1f, 24))
        assertEquals("one below is held at the smallest", -8_388_608L, pcm(Math.nextDown(-1f), 24))
    }

    @Test fun aFloatSampleOfThirtyTwoBitsIsHeldAtTheLargestNumber() {
        assertEquals(0L, pcm(0f, 32))
        assertEquals(1L shl 30, pcm(0.5f, 32))
        assertEquals(Int.MAX_VALUE.toLong(), pcm(1f, 32))
        assertEquals(Int.MAX_VALUE.toLong(), pcm(2f, 32))
        assertEquals(Int.MIN_VALUE.toLong(), pcm(-1f, 32))
        assertEquals(Int.MIN_VALUE.toLong(), pcm(-2f, 32))
    }

    @Test fun aSampleOfSixteenBitsMovesIntoTheTopOfAWiderNumber() {
        fun wide(sample: Short, bits: Int): Long {
            val source = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(sample)
            source.flip()
            val target = ByteBuffer.allocate(bits / 8).order(ByteOrder.LITTLE_ENDIAN)
            PcmConversion.shortToInteger(source, target, 1, bits)
            var value = if (target.array().last() < 0) -1L else 0L
            for (byte in target.array().reversed()) {
                value = (value shl 8) or (byte.toLong() and 0xFF)
            }
            return value
        }
        for ((sample, bits) in listOf(0 to 24, 1 to 24, 32_767 to 24, -32_768 to 24)) {
            assertEquals("$sample in $bits", sample.toLong() shl 8, wide(sample.toShort(), bits))
        }
        for ((sample, bits) in listOf(0 to 32, 1 to 32, 32_767 to 32, -32_768 to 32)) {
            assertEquals("$sample in $bits", sample.toLong() shl 16, wide(sample.toShort(), bits))
        }
    }

    // The volume of a gain

    private fun volume(gain: Double) = Normalization.volume(Normalization.TRACK, gain, null)

    @Test fun aGainIsHeldBetweenMinusFortyDecibelsAndNoChange() {
        for (gain in listOf(0.0, 1.0, 40.0)) assertEquals("$gain", 1f, volume(gain), 0f)
        assertEquals(0.8913f, volume(-1.0), 0.0001f)
        for (gain in listOf(-40.0, -41.0, -400.0, Double.NEGATIVE_INFINITY)) {
            assertEquals("$gain", 0.01f, volume(gain), 0.000001f)
        }
        assertEquals(0.01002f, volume(-39.99), 0.00001f)
        assertEquals(1f, volume(Double.NaN), 0f)
    }

    // The watch of a stalled output

    @Test fun anOutputStandsStillAfterFiveSecondsWithoutAStepOfOneSecond() {
        for (wait in edges(5_000L) + 4_999L) {
            val detector = StallDetector()
            detector.moved(0, 0)
            assertEquals("after $wait ms", wait >= 5_000, detector.stalled(true, wait))
        }
        assertFalse(
            "a player that does not play never stalls",
            StallDetector().stalled(false, 99_999)
        )
    }

    @Test fun aPositionCountsAsProgressFromAStepOfOneSecond() {
        for (step in edges(1_000_000L) + 999_999L) {
            for (sign in listOf(1, -1)) {
                val detector = StallDetector()
                detector.moved(5_000_000, 0)
                detector.moved(5_000_000 + sign * step, 4_000)
                assertEquals(
                    "step $sign * $step",
                    step < 1_000_000,
                    detector.stalled(true, 5_000)
                )
            }
        }
    }

    // Times and sizes of the session and the library

    @Test fun aSessionIsRenewedOneMinuteBeforeItEnds() {
        for (left in edges(60_000L) + listOf(-1L, 59_999L)) {
            val session = Session("a", "r", expiresAt = 1_000_000L + left)
            assertEquals("$left ms left", left <= 60_000, session.needsRefresh(now = 1_000_000L))
        }
    }

    @Test fun theLibraryIsLookedAtAgainTenMinutesAfterAFailure() {
        val wait = LibraryFreshness.RETRY_AFTER_FAILURE_MS
        assertEquals(600_000L, wait)
        assertTrue(LibraryFreshness.mayLook(null, 0))
        for (passed in edges(wait) + (wait - 1)) {
            assertEquals(
                "$passed ms",
                passed >= wait,
                LibraryFreshness.mayLook(
                    1_000L,
                    1_000L + passed
                )
            )
        }
    }

    @Test fun aBackupFileMayHoldOneGibibyte() {
        val limit = 1L shl 30
        assertEquals(limit, BackupFile.MAX_BYTES)
        for (bytes in edges(limit) + -1L) {
            assertEquals("$bytes", bytes > limit, BackupFile.tooLarge(bytes))
        }
    }

    @Test fun aDurationBelowOneSecondIsZeroAndNeverNegative() {
        val shown = mapOf(
            -1L to "0:00", 0L to "0:00", 1L to "0:00", 999L to "0:00", 1_000L to "0:01",
            59_999L to "0:59", 60_000L to "1:00", 3_599_999L to "59:59", 3_600_000L to "60:00"
        )
        for ((milliseconds, text) in shown) {
            assertEquals(
                "$milliseconds",
                text,
                formatDuration(milliseconds)
            )
        }
    }

    // The status of an answer

    @Test fun aStatusFromFiveHundredToFiveHundredNinetyNineIsAFailureOfTheService() {
        val kinds = mapOf(
            0 to Problem.HTTP_OTHER, 1 to Problem.HTTP_OTHER, 399 to Problem.HTTP_OTHER,
            400 to Problem.HTTP_OTHER, 401 to Problem.SESSION_EXPIRED,
            499 to Problem.HTTP_OTHER, 500 to Problem.HTTP_SERVER, 599 to Problem.HTTP_SERVER,
            600 to Problem.HTTP_OTHER
        )
        for ((status, problem) in kinds) assertEquals("$status", problem, Problem.forStatus(status))
    }

    @Test fun aStatusFromFourHundredToFourHundredNinetyNineIsFinalExceptThreeOfThem() {
        for (status in listOf(0, 1, 399, 400, 401, 408, 409, 429, 499, 500, 599, 600)) {
            val final = status in 400..499 && status != 401 && status != 408 && status != 429
            assertEquals("$status", final, ServiceException(status, "x").refused)
        }
    }

    // Queues

    @Test fun aNewTrackGoesAfterTheCurrentOneAndNeverOutsideTheQueue() {
        // The size of the queue, the current place and the place of the new track.
        val places = listOf(
            Triple(0, -1, 0), Triple(0, 0, 0), Triple(0, 1, 0),
            Triple(1, -1, 0), Triple(1, 0, 1), Triple(1, 1, 1), Triple(1, 2, 1),
            Triple(3, -2, 0), Triple(3, -1, 0), Triple(3, 0, 1), Triple(3, 1, 2),
            Triple(3, 2, 3), Triple(3, 3, 3), Triple(3, 4, 3)
        )
        for ((size, current, place) in places) {
            assertEquals(
                "$size tracks, current $current",
                place,
                QueueOrder.insertIndex(List(size) { false }, current, playNext = true)
            )
        }
    }

    private fun restored(size: Int, index: Int) = SavedQueue.read(
        mapOf("queue" to "any", "index" to index)
    ) { List(size) { track("$it") } }

    @Test fun aSavedPlaceStaysInsideTheSavedQueue() {
        for (size in listOf(1, 2, 3)) {
            val places = listOf(Int.MIN_VALUE, -1, 0, 1, size - 1, size, size + 1, Int.MAX_VALUE)
            for (index in places) {
                assertEquals(
                    "$size tracks, place $index",
                    index.coerceIn(0, size - 1),
                    restored(size, index)!!.index
                )
            }
        }
        assertNull("an empty queue is no queue", restored(0, 0))
    }

    @Test fun aChosenTrackIsAPlaceInTheListAndTheFirstOneThatMayPlay() {
        val list = listOf(track("a", ai = true), track("b"), track("c", ai = true), track("d"))
        for (index in listOf(-1, 0, 1, 3, 4, 5)) {
            assertEquals(
                "allowed, $index",
                index.coerceIn(0, 3),
                AiContent.startIndex(list, index, true)
            )
        }
        assertEquals(0, AiContent.startIndex(list, 0, false))
        assertEquals(0, AiContent.startIndex(list, -1, false))
        assertEquals(1, AiContent.startIndex(list, 3, false))
        assertEquals(1, AiContent.startIndex(list, 4, false))
        assertNull(AiContent.startIndex(emptyList(), 0, true))
        assertNull(AiContent.startIndex(listOf(track("a", ai = true)), 0, false))
    }

    @Test fun everyWaitOfTheRetryIsUsedOnceAndTheNextOneIsRefused() {
        val backoff = RetryBackoff(random = Middle)
        val waits = (1..9).map { backoff.next() }
        assertEquals(8, RetryBackoff.DEFAULT_WAITS.size)
        assertEquals(RetryBackoff.DEFAULT_WAITS, waits.take(8))
        assertNull(waits[8])
        backoff.reset()
        assertEquals(2_000L, backoff.next())
        assertNull(RetryBackoff(emptyList()).next())
        val one = RetryBackoff(listOf(6L), Middle)
        assertEquals(6L, one.next())
        assertNull(one.next())
    }

    // Links

    @Test fun aLinkOfTidalNeedsTwoPartsAfterTheNamesThatAreLeftOut() {
        val links = mapOf(
            "https://tidal.com" to null,
            "https://tidal.com/browse" to null,
            "https://tidal.com/track" to null,
            "https://tidal.com/track/1" to TidalLink(TidalLink.Type.TRACK, "1"),
            "https://tidal.com/browse/track/1" to TidalLink(TidalLink.Type.TRACK, "1"),
            "https://tidal.com/track/1/u" to TidalLink(TidalLink.Type.TRACK, "1"),
            "https://tidal.com/track/1/x" to null,
            "https://tidal.com/album/1/track/2" to TidalLink(TidalLink.Type.TRACK, "2"),
            "https://tidal.com/album/1/album/2" to null,
            "https://tidal.com/album/1/track/2/u" to TidalLink(TidalLink.Type.TRACK, "2"),
            "https://tidal.com/a/b/c/d/e" to null
        )
        for ((address, link) in links) assertEquals(address, link, TidalLink.parse(address))
    }

    // Gestures

    @Test fun thePlayerOpensFromHalfWayOrFromAFlingOfAThirdOfItsHeightPerSecond() {
        val fling = PlayerGestures.SHEET_FLING
        assertEquals(0.35f, fling)
        val table = listOf(
            Triple(0.0f, fling, true),
            Triple(0.0f, Math.nextDown(fling), false),
            Triple(1.0f, -fling, false),
            Triple(1.0f, -Math.nextDown(fling), true),
            Triple(0.5f, 0f, true),
            Triple(Math.nextDown(0.5f), 0f, false),
            Triple(0f, 0f, false),
            Triple(1f, 0f, true)
        )
        for ((progress, velocity, opens) in table) {
            assertEquals("$progress at $velocity", opens, PlayerGestures.opens(progress, velocity))
        }
    }

    private fun swipe(offset: Float, velocity: Float = 0f, width: Float = 100f) =
        PlayerGestures.swipe(offset, velocity, width, hasNext = true, hasPrevious = true)

    @Test fun aSwipeChangesTheTrackFromThirtyPercentOfTheWidth() {
        val far = 30f
        assertEquals(PlayerGestures.Swipe.Next, swipe(-far))
        assertEquals(PlayerGestures.Swipe.Stay, swipe(-Math.nextDown(far)))
        assertEquals(PlayerGestures.Swipe.Previous, swipe(far))
        assertEquals(PlayerGestures.Swipe.Stay, swipe(Math.nextDown(far)))
        assertEquals(PlayerGestures.Swipe.Stay, swipe(0f))
        assertEquals(PlayerGestures.Swipe.Stay, swipe(1f))
    }

    @Test fun aFastSwipeNeedsEightPercentOfTheWidthAndOneAndSixTenthsWidthsPerSecond() {
        assertEquals(PlayerGestures.Swipe.Next, swipe(-8f, velocity = -1.6f))
        assertEquals(PlayerGestures.Swipe.Stay, swipe(-7.99f, velocity = -1.6f))
        assertEquals(PlayerGestures.Swipe.Stay, swipe(-8f, velocity = Math.nextUp(-1.6f)))
        assertEquals("the other way", PlayerGestures.Swipe.Stay, swipe(-8f, velocity = 1.6f))
        assertEquals(PlayerGestures.Swipe.Previous, swipe(8f, velocity = 1.6f))
    }

    @Test fun aSwipeOnNothingStaysAndOneTowardNoTrackIsTheEnd() {
        assertEquals(PlayerGestures.Swipe.Stay, swipe(-50f, width = 0f))
        assertEquals(PlayerGestures.Swipe.Stay, swipe(-50f, width = -1f))
        assertEquals(
            PlayerGestures.Swipe.End,
            PlayerGestures.swipe(-30f, 0f, 100f, hasNext = false, hasPrevious = true)
        )
        assertEquals(
            PlayerGestures.Swipe.Start,
            PlayerGestures.swipe(30f, 0f, 100f, hasNext = true, hasPrevious = false)
        )
    }

    // The spectrum

    private val tone = FloatArray(Spectrum.SIZE) {
        (sin(2 * PI * 440 * it / 48_000) + 0.3 * sin(2 * PI * 5_000 * it / 48_000)).toFloat()
    }

    @Test fun anAnalysisReadsFourThousandNinetySixSamples() {
        assertEquals(4096, Spectrum.SIZE)
        for (size in listOf(0, 1, 4_095)) {
            assertThrows("$size samples", IllegalArgumentException::class.java) {
                val _ = Spectrum.bands(FloatArray(size), 48_000)
            }
        }
        for (size in listOf(4_096, 4_097)) {
            assertEquals(32, Spectrum.bands(FloatArray(size), 48_000).size)
        }
    }

    @Test fun aBandIsBetweenZeroAndOne() {
        assertTrue(Spectrum.bands(FloatArray(Spectrum.SIZE), 48_000).all { it == 0f })
        val loud = FloatArray(Spectrum.SIZE) { sin(2 * PI * 8_000 * it / 48_000).toFloat() }
        val levels = Spectrum.bands(loud, 48_000, count = 32, lowHz = 7_900f, highHz = 8_100f)
        assertTrue("${levels.toList()}", levels.all { it in 0f..1f })
        assertEquals("A tone of full scale reaches the top", 1f, levels.max(), 0f)
    }

    @Test fun anAnalysisGivesThirtyTwoBandsFromFortyToSixteenThousandHertz() {
        assertArrayEquals(
            Spectrum.bands(tone, 48_000, count = 32, lowHz = 40f, highHz = 16_000f),
            Spectrum.bands(tone, 48_000),
            0f
        )
        assertEquals(32, SpectrumSmoother().count)
        val analyzer = SpectrumAnalyzer()
        for (count in edges(32)) {
            assertEquals(count, analyzer.bands(tone, 48_000, count = count).size)
            assertEquals(count, Spectrum.bands(tone, 48_000, count = count).size)
        }
        assertThrows(IllegalArgumentException::class.java) {
            val _ = analyzer.bands(tone, 48_000, count = 33, into = FloatArray(32))
        }
        assertEquals(1, analyzer.bands(tone, 48_000, count = 1, into = FloatArray(1)).size)
    }

    @Test fun theTopBandEndsAtSixteenThousandHertzOrAtHalfTheSampleRate() {
        val limited = Spectrum.bands(tone, 32_000)
        assertArrayEquals(limited, Spectrum.bands(tone, 32_000, highHz = 16_000f), 0f)
        assertArrayEquals(limited, Spectrum.bands(tone, 32_000, highHz = 20_000f), 0f)
        assertFalse(limited.contentEquals(Spectrum.bands(tone, 31_998)))
    }

    @Test fun aBarMovesNoMoreThanOneTenthOfASecondAtATime() {
        fun after(seconds: Float) = SpectrumSmoother(2).apply {
            update(floatArrayOf(1f, 1f), seconds)
        }.levels.toList()
        assertEquals("no time, no move", listOf(0f, 0f), after(0f))
        assertEquals("a negative time is none", after(0f), after(-1f))
        assertTrue(after(0.001f)[0] > 0f)
        assertTrue(after(0.099f)[0] < after(0.1f)[0])
        assertEquals(after(0.1f), after(0.11f))
        assertEquals(after(0.1f), after(5f))
    }

    @Test fun theSpectrumRestsWhenEveryBarIsBelowThreeThousandths() {
        val smoother = SpectrumSmoother(1)
        assertTrue(smoother.idle)
        smoother.levels[0] = 0.003f
        assertFalse(smoother.idle)
        smoother.levels[0] = Math.nextDown(0.003f)
        assertTrue(smoother.idle)
        smoother.peaks[0] = 0.003f
        assertFalse(smoother.idle)
    }
}
