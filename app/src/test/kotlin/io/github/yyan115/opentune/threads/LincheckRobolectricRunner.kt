package io.github.yyan115.opentune.threads

import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.internal.bytecode.InstrumentationConfiguration

/**
 * The runner of the checks of threads that need Android. Robolectric loads every class of the test
 * in a class loader of its own, and Lincheck must not be among them: it changes the classes that
 * are loaded, and it defines classes that extend its own, which have to come from one loader.
 */
class LincheckRobolectricRunner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
            .doNotAcquirePackage("org.jetbrains.lincheck")
            .doNotAcquirePackage("org.jetbrains.kotlinx.lincheck")
            .doNotAcquirePackage("sun.nio.ch.lincheck")
            .build()
}
