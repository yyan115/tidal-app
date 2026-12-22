package io.github.yyan115.opentune.threads

import org.junit.Assume.assumeTrue

/**
 * The checks of threads that need Android run only when LINCHECK_ANDROID is set, as in
 * LINCHECK_ANDROID=1 ./gradlew :app:threadChecks. Lincheck changes the classes of Robolectric when
 * such a check starts, which takes about half a minute for each class.
 */
object AndroidThreadChecks {
    fun assumeEnabled() = assumeTrue(
        "Set LINCHECK_ANDROID to run the checks of threads that need Android",
        System.getenv("LINCHECK_ANDROID") != null
    )
}
