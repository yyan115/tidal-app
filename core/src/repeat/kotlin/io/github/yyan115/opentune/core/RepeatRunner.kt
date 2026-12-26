package io.github.yyan115.opentune.core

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
 * Each run sets the property [RUN] to its number, from 1, so that a test can tell the run that it
 * is in. A test that fails in a chosen run proves that a failure is found and named.
 *
 * [checked] puts the checks around a runner that every test of the module passes, so that a check
 * that fails ends the runs as well.
 */
open class RepeatRunner(
    testClass: Class<*>,
    private val tests: List<String>,
    private val runs: Int,
    private val checked: (Runner) -> Runner = { it }
) : Runner() {
    // Without tests to repeat the class holds this one test, which passes, so that it adds no test
    // without a name to the other runs.
    private val idle = Description.createTestDescription(testClass, "nothingToRepeat")
    private val suite = Description.createSuiteDescription(testClass).also { suite ->
        if (tests.isEmpty()) {
            suite.addChild(idle)
        } else {
            runners().forEach { suite.addChild(it.description) }
        }
    }

    override fun getDescription(): Description = suite

    override fun run(notifier: RunNotifier) {
        if (tests.isEmpty()) {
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
            println("RepeatRunner: run $number of $runs, ${tests.size} tests")
            var failed = false
            val inner = RunNotifier()
            inner.addListener(Forward(notifier, number, runs) { failed = true })
            for (runner in runners()) {
                // A test that repeats tests itself clears the property, so each test gets it.
                System.setProperty(RUN, number.toString())
                runner.run(inner)
            }
            if (failed) return
        }
    }

    // A runner holds the state of one run, so each run builds its own.
    private fun runners(): List<Runner> = tests.map { test ->
        val (name, method) = test.split("#", limit = 2).also {
            require(it.size == 2) { "$test is not a test of the form package.Class#method" }
        }
        checked(Request.aClass(Class.forName(name)).filterWith(OneMethod(method)).runner)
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

    companion object {
        /** The property that holds the number of the run that is running, from 1. */
        const val RUN = "opentune.repeat.run"

        /** The tests in a text of names that are separated by spaces or commas. */
        fun names(text: String?): List<String> =
            text.orEmpty().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }

        /** The number of runs in a text, and 1 when there is none. */
        fun runs(text: String?): Int = text?.trim()?.takeIf { it.isNotEmpty() }?.toInt() ?: 1
    }
}
