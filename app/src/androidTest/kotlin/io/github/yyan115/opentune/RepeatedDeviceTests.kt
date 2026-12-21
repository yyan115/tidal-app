package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.RepeatRunner
import org.junit.runner.RunWith

/**
 * The device tests that the checks of a pull request run many times. The runner arguments name
 * them: repeatTests holds the tests and repeatRuns the number of runs. Without them this class
 * holds one test that passes and does nothing.
 */
@RunWith(DeviceRepeats::class)
class RepeatedDeviceTests

class DeviceRepeats(testClass: Class<*>) :
    RepeatRunner(
        testClass,
        RepeatRunner.names(argument("repeatTests")),
        RepeatRunner.runs(argument("repeatRuns"))
    )

private fun argument(name: String): String? = InstrumentationRegistry.getArguments().getString(name)
