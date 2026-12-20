package io.github.yyan115.opentune

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.DebugLog
import org.junit.runner.Description
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

/**
 * Writes the debug log of the app to the log of the device when a device test fails, from the start of that test. The log of the device then shows
 * what the app decided while the test ran, beside what Android did, and the logcat that a run keeps for each test holds both.
 */
class DebugLogOnFailure : RunListener() {
    @Volatile private var startedAt = 0L

    /** Hands the arguments of the tests with generated cases over, which read them as they do on the PC. */
    override fun testRunStarted(description: Description) {
        val arguments = InstrumentationRegistry.getArguments()
        for (name in listOf("GENERATED_SEED", "GENERATED_FACTOR")) {
            arguments.getString(name)?.let {
                System.setProperty(name, it)
            }
        }
    }

    override fun testStarted(description: Description) {
        startedAt = System.currentTimeMillis()
    }

    override fun testFailure(failure: Failure) {
        val app =
            InstrumentationRegistry.getInstrumentation()
                .targetContext.applicationContext as? OpenTuneApp
                ?: return
        val lines = runCatching {
            DebugLog.format(app.debugLog.entries().filter { it.at >= startedAt }, names = false)
        }
            .getOrElse { error -> listOf("debug log unreadable: ${DebugLog.describe(error)}") }
        Log.e(
            TAG,
            "${failure.description.displayName}: ${lines.size} lines of the debug log since the test started"
        )
        lines.forEach { Log.e(TAG, it) }
    }

    private companion object {
        const val TAG = "DebugLogOnFailure"
    }
}
