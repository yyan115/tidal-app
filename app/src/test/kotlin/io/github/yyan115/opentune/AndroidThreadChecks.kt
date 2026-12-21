package io.github.yyan115.opentune

import org.junit.Assume.assumeTrue

/**
 * The checks of threads that need Android run only when LINCHECK_ANDROID is set, and then alone,
 * as in LINCHECK_ANDROID=1 ./gradlew :app:testDebugUnitTest --tests '*ThreadsTest'. Lincheck
 * changes the classes that are loaded, and when Robolectric runs them in the same process as the
 * tests of the rest of the app, the changes reach those tests: the tests of the player then fail to
 * save their queue, and the start of Lincheck can end with a class circularity error.
 */
object AndroidThreadChecks {
    fun assumeEnabled() = assumeTrue(
        "Set LINCHECK_ANDROID to run the checks of threads that need Android",
        System.getenv("LINCHECK_ANDROID") != null
    )
}
