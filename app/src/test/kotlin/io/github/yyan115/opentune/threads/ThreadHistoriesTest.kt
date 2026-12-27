package io.github.yyan115.opentune.threads

import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The checks of threads can fail: model checking and stress testing find a counter that loses an
 * increment, and a counter that does not lose one passes.
 */
class ThreadHistoriesTest {
    private companion object {
        /** The runs of a stress test that has to find the loss, which a pause makes certain. */
        const val ATTEMPTS = 20
    }

    /** A counter whose increment reads and writes in two steps. */
    class Racy {
        private var value = 0
        fun increment(): Int {
            val seen = value
            value = seen + 1
            return seen + 1
        }
    }

    /** The same counter with a pause between the steps, so that stress testing loses increments. */
    class Pausing {
        private var value = 0
        fun increment(): Int {
            val seen = value
            Thread.yield()
            value = seen + 1
            return seen + 1
        }
    }

    class Safe {
        private val value = AtomicInteger()
        fun increment() = value.incrementAndGet()
    }

    /** A counter that refuses the second call before it counts. */
    class Refusing {
        private val calls = AtomicInteger()
        private val value = AtomicInteger()
        fun increment(): Int {
            check(calls.incrementAndGet() != 2) { "Refused" }
            return value.incrementAndGet()
        }
    }

    class Sequential {
        private var value = 0
        fun increment() = ++value
    }

    private fun <R : Any> run(create: () -> R, increment: (R) -> Int) {
        val calls = listOf(Call<R, Sequential>("increment()", increment) { it.increment() })
        ThreadHistories.check(
            ThreadHistories.Scenario(emptyList(), List(2) { calls }, calls),
            invocations = 1_000,
            create,
            { Sequential() }
        )
    }

    /** The counter as a structure, for the form of Lincheck that generates the scenarios. */
    class RacyStructure {
        private val counter = Racy()

        @Operation fun increment() = counter.increment()
    }

    @Test fun modelCheckingFindsALostIncrement() {
        try {
            Lincheck.runConcurrentTest(
                LincheckSettings {
                    modelChecking()
                    scenarioGeneration { sequentialSpecification = Sequential::class.java }
                },
                RacyStructure::class
            )
            fail("A lost increment was not found")
        } catch (error: LincheckAssertionError) {
            val message = error.message.orEmpty()
            assertTrue(message, "Invalid execution results" in message)
        }
    }

    @Test fun stressTestingFindsALostIncrement() {
        try {
            repeat(ATTEMPTS) { run(::Pausing) { it.increment() } }
            fail("A lost increment was not found")
        } catch (error: LincheckAssertionError) {
            assertTrue(error.message.orEmpty(), "No order explains" in error.message.orEmpty())
        }
    }

    @Test fun aCallThatThrowsInAThreadIsFound() {
        try {
            run(::Refusing) { it.increment() }
            fail("The exception of a thread was not found")
        } catch (error: LincheckAssertionError) {
            assertTrue(error.message.orEmpty(), "Refused" in error.message.orEmpty())
        }
    }

    @Test fun anAtomicCounterPasses() {
        run(::Safe) { it.increment() }
    }
}
