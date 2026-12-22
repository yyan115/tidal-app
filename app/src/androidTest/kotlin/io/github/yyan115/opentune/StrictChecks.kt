package io.github.yyan115.opentune

import android.os.StrictMode
import android.os.strictmode.Violation
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor

/**
 * StrictMode for the device tests. The thread policy covers the main thread: a read or a write of
 * a file and a use of the network on it make the app drop frames. The VM policy covers the whole
 * process: a stream, a file or a cursor that nobody closed.
 *
 * Every violation goes to a queue, and [DeviceChecks] fails the test that the queue holds a
 * violation of. The listener runs on the thread that broke the rule (the executor is direct), so
 * the violation is in the queue before that call returns. Both policies use penaltyListener,
 * which exists from Android 9 and so on every version that the app runs on (the minimum is
 * Android 10).
 */
object StrictChecks {
    private val found = ConcurrentLinkedQueue<Violation>()

    fun install() {
        val direct = Executor { it.run() }
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyListener(direct) { found.add(it) }
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .penaltyListener(direct) { found.add(it) }
                .build()
        )
    }

    /**
     * The violations since the last call. A leaked object is reported when the garbage collector
     * finalizes it, so the call first collects garbage and waits for the finalizers.
     */
    fun take(): List<KnownFindings.Finding> {
        Runtime.getRuntime().gc()
        Runtime.getRuntime().runFinalization()
        return generateSequence { found.poll() }.map { violation ->
            KnownFindings.Finding(
                violation.javaClass.simpleName,
                violation.stackTrace.map(StackTraceElement::toString),
                violation.cause?.stackTrace?.map(StackTraceElement::toString)
            )
        }.toList()
    }
}
