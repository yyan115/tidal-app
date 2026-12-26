package io.github.yyan115.opentune.core

import org.junit.internal.runners.ErrorReportingRunner
import org.junit.runner.Description
import org.junit.runner.Request
import org.junit.runner.Runner
import org.junit.runner.manipulation.Filter
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.junit.runner.notification.RunNotifier

/**
 * Runs tests many times in one process, as the checks of a pull request do for the tests that it
 * adds or changes (scripts/changed_tests.py). A test is named as package.Class#method, and a
 * parameterized test runs with each of its parameters. The runs go one after the other, and the
 * runs stop after the first run that had a failure, which the message of the failure names.
 *
 * A parameterized test whose runs take longer than one part of the checks is divided. Each part
 * then runs a share, written as package.Class#method@2of60. The shares take turns with the
 * parameters of all runs, so that together they run each parameter once in each run.
 *
 * Each run sets the property [RUN] to its number, from 1, so that a test can tell the run that it
 * is in. A test that fails in a chosen run proves that a failure is found and named.
 *
 * [checked] puts the checks around a runner that every test of the module passes, so that a check
 * that fails ends the runs as well. No run begins after [until], and the runs fail when they stop
 * there, because the job that runs them would be cancelled without a report of their times.
 */
open class RepeatRunner(
    testClass: Class<*>,
    tests: List<String>,
    private val runs: Int,
    private val checked: (Runner) -> Runner = { it }
) : Runner() {
    /** The time in milliseconds since 1970 after which no further run begins, or null for none. */
    protected open val until: Long? = null

    private val asked = tests.map(::Asked)
    private val inTime = Description.createTestDescription(testClass, "theRunsEndInTheirTime")

    // Without tests to repeat the class holds this one test, which passes, so that it adds no test
    // without a name to the other runs.
    private val idle = Description.createTestDescription(testClass, "nothingToRepeat")
    private val suite = Description.createSuiteDescription(testClass).also { suite ->
        if (asked.isEmpty()) suite.addChild(idle)
        for (test in asked) {
            if (test.shares == 1) {
                suite.addChild(checked(test.runner()).description)
            } else {
                (1..runs).flatMap(test::rows).distinct().forEach(suite::addChild)
            }
        }
    }

    override fun getDescription(): Description = suite

    override fun run(notifier: RunNotifier) {
        if (asked.isEmpty()) {
            notifier.fireTestStarted(idle)
            notifier.fireTestFinished(idle)
            return
        }
        try {
            repeat(notifier)
        } finally {
            // No run is left behind in the property for the tests that run after these.
            System.clearProperty(RUN)
        }
    }

    private fun repeat(notifier: RunNotifier) {
        for (number in 1..runs) {
            // The log of the run tells how many runs there were, because the report of a device run
            // holds each test once.
            println("RepeatRunner: run $number of $runs, ${asked.size} tests")
            var failed = false
            val inner = RunNotifier()
            inner.addListener(Forward(notifier, number, runs) { failed = true })
            for (runner in runners(number)) {
                // A test that repeats tests itself clears the property, so each test gets it.
                System.setProperty(RUN, number.toString())
                runner.run(inner)
            }
            if (failed) return
            if (number < runs && until?.let { System.currentTimeMillis() >= it } == true) {
                tooLong(notifier, number)
                return
            }
        }
    }

    private fun tooLong(notifier: RunNotifier, done: Int) {
        val text = "The runs stopped after run $done of $runs, because their time was over"
        notifier.fireTestStarted(inTime)
        notifier.fireTestFailure(Failure(inTime, AssertionError(text)))
        notifier.fireTestFinished(inTime)
    }

    // A runner holds the state of one run, so each run builds its own.
    private fun runners(run: Int): List<Runner> =
        asked.mapNotNull { if (it.shares == 1) it.runner() else it.runner(run) }.map(checked)

    /** A test of the list, or a share of it. */
    private class Asked(text: String) {
        private val parts = requireNotNull(FORM.matchEntire(text)) {
            "$text is not a test of the form package.Class#method"
        }.groupValues
        private val testClass = Class.forName(parts[1])
        private val share = parts[3].ifEmpty { "1" }.toInt()
        val shares = parts[4].ifEmpty { "1" }.toInt()

        init {
            require(share in 1..shares) { "$text is no share of the test" }
        }

        /** The whole test. */
        fun runner(): Runner = filtered(OneMethod(parts[2]))

        /** The parameters of a run that belong to the share. */
        fun rows(run: Int): List<Description> {
            val all = leaves(runner().description)
            return all.filterIndexed { index, _ ->
                ((run - 1) * all.size + index) % shares == share - 1
            }
        }

        /** The share of a run, or null when none of its parameters belongs to the share. */
        fun runner(run: Int): Runner? = rows(run).toSet().takeIf { it.isNotEmpty() }?.let {
            // A test that does not exist has a runner that reports it, and no filter finds it.
            val whole = runner()
            if (whole is ErrorReportingRunner) whole else filtered(Rows(it))
        }

        // A request keeps its runner and what a filter took out of it, so each use has its own.
        private fun filtered(filter: Filter) = Request.aClass(testClass).filterWith(filter).runner

        private fun leaves(description: Description): List<Description> =
            if (description.isTest) listOf(description) else description.children.flatMap(::leaves)
    }

    /** Passes what the runners report on, and names the run in each failure. */
    private class Forward(
        private val notifier: RunNotifier,
        private val run: Int,
        private val runs: Int,
        private val onFailure: () -> Unit
    ) : RunListener() {
        override fun testStarted(description: Description) = notifier.fireTestStarted(description)

        override fun testFinished(description: Description) = notifier.fireTestFinished(description)

        override fun testIgnored(description: Description) = notifier.fireTestIgnored(description)

        override fun testAssumptionFailure(failure: Failure) =
            notifier.fireTestAssumptionFailed(failure)

        override fun testFailure(failure: Failure) {
            onFailure()
            val text = "Run $run of $runs failed: ${failure.exception}"
            notifier.fireTestFailure(
                Failure(failure.description, AssertionError(text, failure.exception))
            )
        }
    }

    /** The tests of one method, with every parameter of a parameterized test. */
    private class OneMethod(private val method: String) : Filter() {
        override fun shouldRun(description: Description): Boolean = if (description.isTest) {
            description.methodName?.substringBefore('[') == method
        } else {
            description.children.any(::shouldRun)
        }

        override fun describe() = "the method $method"
    }

    /** The parameters of a share. */
    private class Rows(private val rows: Set<Description>) : Filter() {
        override fun shouldRun(description: Description): Boolean =
            if (description.isTest) description in rows else description.children.any(::shouldRun)

        override fun describe() = "${rows.size} parameters of a share"
    }

    companion object {
        private val FORM = Regex("([^#@]+)#([^#@]+)(?:@(\\d+)of(\\d+))?")

        /** The property that holds the number of the run that is running, from 1. */
        const val RUN = "opentune.repeat.run"

        /** The tests in a text of names that are separated by spaces or commas. */
        fun names(text: String?): List<String> =
            text.orEmpty().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }

        /** The number of runs in a text, and 1 when there is none. */
        fun runs(text: String?): Int = text?.trim()?.takeIf { it.isNotEmpty() }?.toInt() ?: 1
    }
}
