package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupBoundsTest {
    @Test fun aTextOfTwentyThousandCharsStaysAndALongerOneIsCut() {
        for (length in listOf(0, 19_999, 20_000, 20_001, 3_000_000)) {
            assertEquals(minOf(length, 20_000), BackupBounds.text("x".repeat(length)).length)
        }
    }

    @Test fun aSongKeepsSixteenTags() {
        for (count in listOf(0, 15, 16, 17)) {
            val song = Track("1", "Title", "Artist", tags = List(count) { "tag $it" })
            assertEquals(minOf(count, 16), BackupBounds.track(song).tags.size)
        }
    }

    @Test fun aPlayKeepsItsTimeAndCountsAWeekAtMost() {
        val time = 1_700_000_000_000L
        val week = 604_800_000L
        for ((given, held) in listOf(-1L to 0L, 0L to 0L, time to time, time * 2 to time * 2)) {
            assertEquals(held, BackupBounds.playedAt(given))
        }
        for ((given, held) in listOf(-1L to 0L, 0L to 0L, week to week, week + 1 to week)) {
            assertEquals(held, BackupBounds.listened(given))
        }
    }

    @Test fun anIdHasTheFormOfAnIdOfASong() {
        val good = listOf("1", "424242", "36b7f2c8-90a1-4c1e-9d0e-1f2a3b4c5d6e", "local:ab12")
        val bad = listOf("", "local:", "a/b", "..", "a..b", "a b", "a?b", "a#b", "x".repeat(101))
        good.forEach { assertTrue(it, BackupBounds.isId(it)) }
        bad.forEach { assertFalse(it, BackupBounds.isId(it)) }
    }
}
