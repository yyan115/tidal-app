package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.internal.builders.AllDefaultPossibilitiesBuilder
import org.junit.internal.builders.JUnit4Builder
import org.junit.runner.Description
import org.junit.runner.Runner
import org.junit.runner.manipulation.Filter
import org.junit.runner.manipulation.Filterable
import org.junit.runner.manipulation.Sortable
import org.junit.runner.manipulation.Sorter
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.junit.runner.notification.RunNotifier

/**
 * Builds the runner that a test class asks for, and puts [CheckedRunner] around it. The test runner
 * of AndroidX asks it for every class before it builds a runner of its own.
 */
@UnstableApi
class CheckedRunnerBuilder : AllDefaultPossibilitiesBuilder() {
    // The test app holds the classes of its libraries as well, and none of them is a test.
    override fun runnerForClass(testClass: Class<*>): Runner? =
        if (testClass.name.startsWith(TESTS)) {
            super.runnerForClass(testClass)?.let(::CheckedRunner)
        } else {
            null
        }

    // A class that names no runner runs as one of AndroidJUnit4, which holds each test to its time
    // limit.
    override fun junit4Builder(): JUnit4Builder = object : JUnit4Builder() {
        override fun runnerForClass(testClass: Class<*>): Runner? = if (hasTests(testClass)) {
            AndroidJUnit4(testClass)
        } else {
            null
        }
    }

    private fun hasTests(testClass: Class<*>) =
        testClass.methods.any { it.isAnnotationPresent(Test::class.java) }

    private companion object {
        const val TESTS = "io.github.yyan115.opentune."
    }
}

/** Runs [tests] and fails each test after which [DeviceChecks] finds a problem. */
@UnstableApi
class CheckedRunner(private val tests: Runner) :
    Runner(),
    Filterable,
    Sortable {
    override fun getDescription(): Description = tests.description

    override fun filter(filter: Filter) = filter.apply(tests)

    override fun sort(sorter: Sorter) = sorter.apply(tests)

    override fun run(notifier: RunNotifier) {
        val inner = RunNotifier()
        inner.addListener(Checked(notifier))
        tests.run(inner)
    }

    /** Passes what the runner reports on, and adds the failure of a check before a test ends. */
    private class Checked(private val notifier: RunNotifier) : RunListener() {
        private var failed = false

        override fun testSuiteStarted(description: Description) =
            notifier.fireTestSuiteStarted(description)

        override fun testSuiteFinished(description: Description) =
            notifier.fireTestSuiteFinished(description)

        override fun testStarted(description: Description) {
            failed = false
            DeviceChecks.testStarts(description.displayName)
            notifier.fireTestStarted(description)
        }

        override fun testFailure(failure: Failure) {
            failed = true
            notifier.fireTestFailure(failure)
        }

        override fun testAssumptionFailure(failure: Failure) =
            notifier.fireTestAssumptionFailed(failure)

        override fun testIgnored(description: Description) = notifier.fireTestIgnored(description)

        override fun testFinished(description: Description) {
            // A test that failed by itself keeps its own message, and the log holds the other one.
            val problem = DeviceChecks.testEnds(description.displayName)
            if (problem != null && !failed) {
                notifier.fireTestFailure(Failure(description, AssertionError(problem)))
            }
            notifier.fireTestFinished(description)
        }
    }
}
