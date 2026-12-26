package io.github.yyan115.opentune.core

import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Result
import org.junit.runner.RunWith
import org.junit.runner.Runner
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunNotifier
import org.junit.runners.Parameterized

/** What the sample tests did, in order. */
private val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

/** Whether a test of the runner is running, which arms the sample that fails in a run. */
private val armed = AtomicBoolean(false)

/**
 * Tests that the many runs are run on. They pass when they run alone, or in the many runs of the
 * checks, and the one that fails in the third run does so only inside a test of the runner.
 */
class RepeatSamples {
    @Test fun passes() {
        calls += "passes"
    }

    @Test fun failsInTheThirdRun() {
        val run = System.getProperty(RepeatRunner.RUN)
        calls += "run $run"
        check(!armed.get() || run != "3") { "The third run is the one that fails" }
    }
}

/** A test that runs tests many times itself, as the test of the runner does. */
class NestedRepeatSample {
    @Test fun runsOtherTestsManyTimes() {
        val tests = listOf("${RepeatSamples::class.java.name}#passes")
        JUnitCore().run(RepeatRunner(RepeatedUnitTests::class.java, tests, 2))
    }
}

@RunWith(Parameterized::class)
class ParameterizedRepeatSamples(private val size: Int) {
    @Test fun runsWithEachSize() {
        calls += "size $size"
    }

    @Test fun namesItsRun() {
        calls += "size $size in run ${System.getProperty(RepeatRunner.RUN)}"
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} songs")
        fun sizes() = listOf(arrayOf<Any>(500), arrayOf<Any>(1000))
    }
}

class RepeatRunnerTest {
    private val samples = RepeatSamples::class.java.name
    private val sizes = ParameterizedRepeatSamples::class.java.name

    @Before fun clear() {
        calls.clear()
        armed.set(true)
    }

    @After fun disarm() = armed.set(false)

    private fun run(runs: Int, vararg tests: String): Result =
        JUnitCore().run(RepeatRunner(RepeatedUnitTests::class.java, tests.toList(), runs))

    @Test fun everyTestRunsInEveryRun() {
        val result = run(3, "$samples#passes")
        assertEquals(0, result.failureCount)
        assertEquals(3, result.runCount)
        assertEquals(listOf("passes", "passes", "passes"), calls)
    }

    @Test fun aFailureNamesItsRunAndStopsTheRunsAfterIt() {
        val result = run(5, "$samples#failsInTheThirdRun")
        assertEquals(1, result.failureCount)
        assertTrue(result.failures[0].message!!.startsWith("Run 3 of 5 failed"))
        assertEquals(listOf("run 1", "run 2", "run 3"), calls)
    }

    /** A check around the runner that fails the test in its second run. */
    private class Checked(private val tests: Runner, private val run: Int) : Runner() {
        override fun getDescription(): Description = tests.description

        override fun run(notifier: RunNotifier) {
            tests.run(notifier)
            if (run != 2) return
            val test = description.children.single()
            notifier.fireTestFailure(Failure(test, AssertionError("The check failed")))
        }
    }

    @Test fun aFailureOfTheChecksAroundTheTestsStopsTheRunsAsWell() {
        var built = -1
        val repeats = RepeatRunner(
            RepeatedUnitTests::class.java,
            listOf("$samples#passes"),
            5
        ) { Checked(it, ++built) }
        val result = JUnitCore().run(repeats)
        assertEquals(listOf("passes", "passes"), calls)
        assertTrue(result.failures.single().message!!.startsWith("Run 2 of 5 failed"))
    }

    @Test fun theOtherTestsOfTheFailingRunFinishBeforeTheRunsStop() {
        val result = run(4, "$samples#failsInTheThirdRun", "$samples#passes")
        assertEquals(1, result.failureCount)
        assertEquals(listOf("run 1", "passes", "run 2", "passes", "run 3", "passes"), calls)
    }

    /** The runs of one test with the time after which no run begins. */
    private fun runUntil(time: Long, runs: Int): Result {
        val tests = listOf("$samples#passes")
        val repeats = object : RepeatRunner(RepeatedUnitTests::class.java, tests, runs) {
            override val until = time
        }
        return JUnitCore().run(repeats)
    }

    @Test fun noRunBeginsAfterTheTimeOfTheRunsAndTheyFail() {
        val result = runUntil(0, 5)
        assertEquals(listOf("passes"), calls)
        val message = result.failures.single().message!!
        assertTrue(message, message.startsWith("The runs stopped after run 1 of 5"))
    }

    @Test fun runsThatEndInTheirTimeAllRunAndTheLastOneMayEndAfterIt() {
        assertEquals(0, runUntil(Long.MAX_VALUE, 3).failureCount)
        assertEquals(0, runUntil(0, 1).failureCount)
        assertEquals(listOf("passes", "passes", "passes", "passes"), calls)
    }

    @Test fun aParameterizedTestRunsWithEachParameterInEachRun() {
        val result = run(2, "$sizes#runsWithEachSize")
        assertEquals(0, result.failureCount)
        assertEquals(listOf("size 500", "size 1000", "size 500", "size 1000"), calls)
    }

    @Test fun theSharesOfATestRunEachParameterOnceInEachRun() {
        val all = (1..5).flatMap { run -> listOf("size 500 in run $run", "size 1000 in run $run") }
        for (shares in listOf(2, 3, 4, 10)) {
            calls.clear()
            val counts = (1..shares).map { share ->
                val before = calls.size
                val result = run(5, "$sizes#namesItsRun@${share}of$shares")
                assertEquals(0, result.failureCount)
                assertEquals(calls.size - before, result.runCount)
                result.runCount
            }
            assertEquals("$shares shares", all.sorted(), calls.sorted())
            assertTrue("$shares shares: $counts", counts.max() - counts.min() <= 1)
        }
    }

    @Test fun aShareStandsBesideWholeTests() {
        val result = run(2, "$samples#passes", "$sizes#runsWithEachSize@2of4")
        assertEquals(0, result.failureCount)
        assertEquals(listOf("passes", "size 1000", "passes"), calls)
    }

    @Test fun aTestThatDoesNotExistFails() {
        for (missing in listOf("$samples#missing", "$samples#missing@2of2")) {
            val result = run(2, missing)
            assertEquals(missing, 1, result.failureCount)
            assertTrue(result.failures[0].message!!.contains("No tests found"))
        }
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun aShareThatIsNoneIsRefused() {
        for (share in listOf("@0of2", "@3of2", "@2", "@of2", "@1of2@1of2", "")) {
            val test = if (share.isEmpty()) "$samples#" else "$sizes#runsWithEachSize$share"
            val error = runCatching { run(2, test) }.exceptionOrNull()
            assertTrue("$test: $error", error is IllegalArgumentException)
        }
    }

    @Test fun aNameWithoutAMethodIsRefused() {
        val error = runCatching { run(2, samples) }.exceptionOrNull()
        assertTrue(error.toString(), error is IllegalArgumentException)
    }

    @Test fun withoutTestsOnlyAnIdleTestRuns() {
        val result = run(3)
        assertEquals(1, result.runCount)
        assertEquals(0, result.failureCount)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun aRunInsideARunLeavesTheNumberOfTheOuterRunToTheNextTest() {
        val nested = "${NestedRepeatSample::class.java.name}#runsOtherTestsManyTimes"
        val result = run(2, nested, "$samples#failsInTheThirdRun")
        assertEquals(0, result.failureCount)
        assertEquals(listOf("run 1", "run 2"), calls.filter { it.startsWith("run") })
    }

    @Test fun noRunIsLeftInTheProperty() {
        val _ = run(5, "$samples#failsInTheThirdRun")
        assertNull(System.getProperty(RepeatRunner.RUN))
        val _ = run(2, "$samples#passes")
        assertNull(System.getProperty(RepeatRunner.RUN))
    }

    @Test fun theTestsAndTheRunsComeFromTextsThatTheChecksGive() {
        assertEquals(listOf("a.B#c", "d.E#f"), RepeatRunner.names(" a.B#c d.E#f\n"))
        assertEquals(listOf("a.B#c", "d.E#f"), RepeatRunner.names("a.B#c,d.E#f"))
        assertEquals(emptyList<String>(), RepeatRunner.names(null))
        assertEquals(50, RepeatRunner.runs("50"))
        assertEquals(1, RepeatRunner.runs(null))
        assertEquals(1, RepeatRunner.runs(" "))
    }
}
