package io.github.yyan115.opentune.core

import org.junit.runner.RunWith

/**
 * The unit tests that the checks of a pull request run many times. The environment names them:
 * REPEAT_TESTS holds the tests and REPEAT_RUNS the number of runs. Without them this class holds
 * one test that passes and does nothing.
 */
@RunWith(UnitRepeats::class)
class RepeatedUnitTests

class UnitRepeats(testClass: Class<*>) :
    RepeatRunner(
        testClass,
        RepeatRunner.names(System.getenv("REPEAT_TESTS")),
        RepeatRunner.runs(System.getenv("REPEAT_RUNS"))
    )
