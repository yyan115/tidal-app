package io.github.yyan115.opentune.core

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** A chain ends with its data or at the limit, whichever comes first. */
class ChainsTest {
    /** Two errors that name each other as their cause, as Java allows. */
    private fun circle(): Pair<Exception, Exception> {
        val first = IOException("first")
        val second = IllegalStateException("second", first)
        first.initCause(second)
        return first to second
    }

    @Test fun theCausesOfAnErrorComeFromTheOutsideToTheInside() {
        val inside = IOException("inside")
        val outside = IllegalStateException("outside", RuntimeException("middle", inside))
        assertEquals(listOf("outside", "middle", "inside"), outside.causes.map { it.message })
        assertEquals(listOf(inside), inside.causes)
    }

    @Test fun twoErrorsThatNameEachOtherAreFollowedOneHundredSteps() {
        val (first, second) = circle()
        assertEquals(100, first.causes.size)
        assertSame(first, first.causes.first())
        assertSame("Every second error is the other one", second, first.causes.last())
    }

    @Test fun aChainIsFollowedToItsEndOrToTheLimit() {
        for ((length, limit) in listOf(
            1 to 3,
            2 to 3,
            3 to 3,
            4 to 3,
            99 to 100,
            100 to 100,
            101 to 100
        )) {
            val steps = chain(1, limit) { (it + 1).takeIf { next -> next <= length } }
            assertEquals("$length steps, limit $limit", (1..minOf(length, limit)).toList(), steps)
        }
        assertEquals("The usual limit", 100, chain(1) { it }.size)
        assertEquals("No start", emptyList<Int>(), chain(null as Int?) { it })
    }
}
