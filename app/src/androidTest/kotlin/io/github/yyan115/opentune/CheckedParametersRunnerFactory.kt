package io.github.yyan115.opentune

import org.junit.runner.Runner
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.Statement
import org.junit.runners.parameterized.BlockJUnit4ClassRunnerWithParameters
import org.junit.runners.parameterized.ParametersRunnerFactory
import org.junit.runners.parameterized.TestWithParameters

/**
 * Gives a class with the Parameterized runner the checks of [DeviceChecks], as
 * [CheckedTestRunner] gives them to the other classes. The class names it with
 * `@Parameterized.UseParametersRunnerFactory(CheckedParametersRunnerFactory::class)`.
 */
class CheckedParametersRunnerFactory : ParametersRunnerFactory {
    override fun createRunnerForTestWithParameters(test: TestWithParameters): Runner =
        object : BlockJUnit4ClassRunnerWithParameters(test) {
            override fun methodBlock(method: FrameworkMethod): Statement =
                DeviceChecks().apply(super.methodBlock(method), describeChild(method))
        }
}
