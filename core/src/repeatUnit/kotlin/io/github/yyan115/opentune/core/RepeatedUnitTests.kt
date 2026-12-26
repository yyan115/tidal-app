package io.github.yyan115.opentune.core

import org.junit.runner.RunWith

/**
 * The unit tests that the checks of a pull request run many times. The environment names them:
 * REPEAT_TESTS holds the tests and REPEAT_RUNS the number of runs. Without them this class holds
 * one test that passes and does nothing. REPEAT_UNTIL names the time in seconds since 1970 after
 * which no run begins.
 */
@RunWith(UnitRepeats::class)
class RepeatedUnitTests

class UnitRepeats(testClass: Class<*>) :
    RepeatRunner(
        testClass,
        RepeatRunner.names(System.getenv("REPEAT_TESTS")),
        RepeatRunner.runs(System.getenv("REPEAT_RUNS"))
    ) {
    override val until = System.getenv("REPEAT_UNTIL")?.toLong()?.times(MILLISECONDS)

    private companion object {
        const val MILLISECONDS = 1000L
    }
}
