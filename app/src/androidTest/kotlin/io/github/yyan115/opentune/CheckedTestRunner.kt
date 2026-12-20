package io.github.yyan115.opentune

import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.Statement

/**
 * The runner behind AndroidJUnit4 in the device tests. It is the runner of Android Test with one
 * addition: [DeviceChecks] wraps every test, around all rules of the class, so that it sees what
 * the rules start and what they leave behind. A test class needs nothing of its own for this.
 */
class CheckedTestRunner(testClass: Class<*>) : AndroidJUnit4ClassRunner(testClass) {
    override fun methodBlock(method: FrameworkMethod): Statement =
        DeviceChecks().apply(super.methodBlock(method), describeChild(method))
}
