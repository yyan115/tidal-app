package io.github.yyan115.opentune

import io.github.yyan115.opentune.ui.ListPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListPositionTest {
    private val rows = List(10) { 100 }

    @Test fun aListIsLongFromFourScreens() {
        assertFalse(
            ListPosition.of(
                total = 39,
                viewport = 1_000,
                sizes = rows,
                first = 0,
                offset = 0,
                firstKey = 0
            ).long
        )
        assertTrue(
            ListPosition.of(
                total = 40,
                viewport = 1_000,
                sizes = rows,
                first = 0,
                offset = 0,
                firstKey = 0
            ).long
        )
    }

    @Test fun theFractionRunsFromTheTopToTheLastScreen() {
        assertEquals(0f, ListPosition.of(100, 1_000, rows, 0, 0, 0).fraction)
        assertEquals(0.5f, ListPosition.of(100, 1_000, rows, 45, 0, 45).fraction, 0.001f)
        assertEquals(1f, ListPosition.of(100, 1_000, rows, 90, 0, 90).fraction)
        assertEquals(
            "Half a row counts",
            0.5f,
            ListPosition.of(100, 1_000, rows, 44, 50, 44).fraction,
            0.02f
        )
    }

    @Test fun aFractionLeadsToItsRow() {
        val position = ListPosition.of(100, 1_000, rows, 0, 0, 0)
        assertEquals(0 to 0, position.target(0f))
        assertEquals(45 to 0, position.target(0.5f))
        assertEquals(
            "The bottom is the end of the last row, however high the rows are",
            99 to 1_000,
            position.target(1f)
        )
    }

    @Test fun anEmptyListIsNoList() {
        assertFalse(ListPosition.of(0, 1_000, emptyList(), 0, 0, null).long)
    }

    @Test fun aTitleStandsUnderItsFirstLetter() {
        assertEquals("A", ListPosition.letter("  abba"))
        assertEquals("É", ListPosition.letter("été"))
        assertEquals("#", ListPosition.letter("2Pac"))
        assertEquals(null, ListPosition.letter(" "))
    }
}
