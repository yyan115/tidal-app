package io.github.yyan115.opentune.core

import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.int
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests with damaged answers try their cases on several threads on the computer that builds.
 * Each case is still tried once, with the cases of one thread, and a failure still fails the test.
 */
class TryEachTest {
    @OptIn(ExperimentalKotest::class)
    private val config = PropTestConfig(seed = 42, iterations = 500)
    private val cases = Arb.int(0..1_000_000)

    private fun tried(threads: Int): List<Int> {
        val tried = ConcurrentLinkedQueue<Int>()
        tryEach(config, cases, {}, threads) { tried += it }
        return tried.toList().sorted()
    }

    @Test fun severalThreadsTryTheCasesOfOneThread() {
        val one = tried(1)
        assertEquals(500, one.size)
        assertEquals(one, tried(4))
    }

    /** A stand-in that says when two cases use it at the same time. */
    private class StandIn {
        val inUse = AtomicBoolean()
    }

    @Test fun eachThreadHasAStandInOfItsOwn() {
        val made = AtomicInteger()
        tryEach(
            config,
            cases,
            {
                made.incrementAndGet()
                StandIn()
            },
            4
        ) {
            assertFalse("Two cases at once on one stand-in", inUse.getAndSet(true))
            Thread.yield()
            inUse.set(false)
        }
        assertEquals(4, made.get())
    }

    @Test fun aCaseThatFailsFailsTheTestAndNamesTheNumberOfTheCases() {
        for (threads in listOf(1, 4)) {
            val failure = runCatching {
                tryEach(config, cases, {}, threads) { check(it % 7 != 0) { "Case $it" } }
            }.exceptionOrNull()
            val message = failure?.message.orEmpty()
            assertTrue("$threads threads: $message", "Case " in message && "42" in message)
        }
    }
}
