package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.NextJob
import org.junit.Assert.assertEquals
import org.junit.Test

class NextJobTest {
    @Test fun twoJobsBeginTenSecondsApart() {
        for ((run, wait) in mapOf(0L to 10_000L, 4_000L to 6_000L, 9_999L to 1L, 10_000L to 0L)) {
            assertEquals("After $run ms", wait, NextJob.after(run).delayMillis)
        }
        assertEquals(0, NextJob.after(3_600_000).delayMillis)
    }

    @Test fun aQueueThatStandsStillWaitsTwiceAsLongEachTimeUpToFiveHours() {
        val waits = listOf(0, 1, 2, 10, 11, 12, 100).associateWith {
            val next = NextJob.standingStill(it, needsRoom = false)
            assertEquals(it + 1, next.stoodStill)
            next.delayMillis / 1_000
        }
        assertEquals(
            mapOf(
                0 to 10L,
                1 to 20L,
                2 to 40L,
                10 to 10_240L,
                11 to 18_000L,
                12 to 18_000L,
                100 to 18_000L
            ),
            waits
        )
    }
}
