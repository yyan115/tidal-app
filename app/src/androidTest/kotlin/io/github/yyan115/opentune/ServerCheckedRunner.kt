package io.github.yyan115.opentune

import android.os.Bundle
import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import androidx.test.runner.AndroidJUnitRunner
import org.junit.runner.Runner
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.Statement
import org.junit.runners.parameterized.BlockJUnit4ClassRunnerWithParameters
import org.junit.runners.parameterized.ParametersRunnerFactory
import org.junit.runners.parameterized.TestWithParameters

/**
 * The runner of the device tests. It starts the recorder of connections before the app creates its
 * clients, and every test class runs through [ServerCheckedTestRunner], which wraps each test in
 * [AllowedServersCheck]. It is in the test app only.
 */
class ServerCheckedRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        AllowedServersCheck.install()
        // AndroidJUnit4 reads the runner of its tests from this property.
        System.setProperty("android.junit.runner", ServerCheckedTestRunner::class.java.name)
        super.onCreate(arguments)
    }
}

/** The runner behind AndroidJUnit4 in the device tests, with [AllowedServersCheck] added. */
class ServerCheckedTestRunner(testClass: Class<*>) : AndroidJUnit4ClassRunner(testClass) {
    override fun methodBlock(method: FrameworkMethod): Statement =
        AllowedServersCheck().apply(super.methodBlock(method), describeChild(method))
}

/**
 * Gives a class with the Parameterized runner the same check. The class names it with
 * `@Parameterized.UseParametersRunnerFactory(ServerCheckedParametersRunnerFactory::class)`.
 */
class ServerCheckedParametersRunnerFactory : ParametersRunnerFactory {
    override fun createRunnerForTestWithParameters(test: TestWithParameters): Runner =
        object : BlockJUnit4ClassRunnerWithParameters(test) {
            override fun methodBlock(method: FrameworkMethod): Statement =
                AllowedServersCheck().apply(super.methodBlock(method), describeChild(method))
        }
}
