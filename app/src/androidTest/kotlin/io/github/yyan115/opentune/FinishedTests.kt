package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.runner.Description
import org.junit.runner.manipulation.Filter

/**
 * Leaves out the tests that have a result already. A job whose emulator is lost in the middle of
 * the tests starts it again once and runs only the tests that are left
 * (scripts/run_tests_with_adb.py).
 *
 * The runner argument finishedTests is the path of a file with one name on each line, in the form
 * of [DeviceTestParts.nameOf]. Without it every test runs.
 */
class FinishedTests internal constructor(private val finished: Set<String>) : Filter() {
    constructor() : this(
        InstrumentationRegistry.getArguments().getString("finishedTests")
            ?.let { File(it).readLines().toSet() }.orEmpty()
    )

    // A class or a group of a parameterized class runs when one of its tests runs.
    override fun shouldRun(description: Description): Boolean = if (description.isTest) {
        DeviceTestParts.nameOf(description) !in finished
    } else {
        description.children.any(::shouldRun)
    }

    override fun describe() = "all tests but the ${finished.size} that have a result"
}
