package io.github.yyan115.opentune

import android.app.ApplicationExitInfo
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.data.Fault
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lines that an earlier run of the app leaves in the log, from what Android keeps of it. */
class EarlierExitTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val trace = """
        "Signal Catcher" daemon prio=10 tid=2 Runnable
          at nothing.Here(Here.java:1)

        "main" prio=5 tid=1 Blocked
          at android.media.AudioTrack.native_stop(Native method)
          at io.github.yyan115.opentune.playback.Output.stop(Output.kt:12)

        "binder:123_1" prio=5 tid=12 Native
    """.trimIndent()

    private fun exit(
        reason: Int,
        description: String? = null,
        status: Int = 0,
        trace: String? = null
    ) = DebugReport.EarlierExit(reason, 1_765_000_000_000, description, status, 100) { trace }

    @Test fun aFrozenAppIsWrittenAsNotRespondingWithItsMainThread() {
        val (fault, line) = DebugReport.exitLine(
            exit(ApplicationExitInfo.REASON_ANR, "Input dispatching timed out", trace = trace),
            utc
        )
        assertEquals(Fault.NOT_RESPONDING, fault)
        assertEquals(
            "on 2025-12-06 05:46:40, \"Input dispatching timed out\", importance 100, " +
                "main thread: \"main\" prio=5 tid=1 Blocked | " +
                "at android.media.AudioTrack.native_stop(Native method) | " +
                "at io.github.yyan115.opentune.playback.Output.stop(Output.kt:12)",
            line
        )
    }

    @Test fun aNativeCrashIsWrittenWithItsSignal() {
        val (fault, line) = DebugReport.exitLine(
            exit(ApplicationExitInfo.REASON_CRASH_NATIVE, status = 11, trace = "no main here"),
            utc
        )
        assertEquals(Fault.CRASH_NATIVE, fault)
        assertTrue(line, line.contains("status 11") && line.endsWith("trace without a main thread"))
    }

    @Test fun anAppClosedForMemoryIsAFault() {
        val (fault, line) = DebugReport.exitLine(exit(ApplicationExitInfo.REASON_LOW_MEMORY), utc)
        assertEquals(Fault.KILLED_FOR_MEMORY, fault)
        assertEquals("on 2025-12-06 05:46:40, importance 100", line)
    }

    @Test fun anExitWithoutAFaultNamesItsReason() {
        val (fault, line) = DebugReport.exitLine(
            exit(ApplicationExitInfo.REASON_USER_REQUESTED, "remove task"),
            utc
        )
        assertNull(fault)
        assertEquals(
            "stopped by the user or removed from recent apps, on 2025-12-06 05:46:40, \"remove task\", importance 100",
            line
        )
    }
}
