package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A crash ends the app, so the handler of the app writes its line through [DebugLog.crash] before Android ends the process, and that line is
 * on the storage when crash returns. A device test cannot survive the crash of its own app, so this test throws in a thread and hands the
 * error to the log as the handler does.
 */
class CrashLineTest {
    @Test fun aCrashIsOnTheStorageWithItsCauseBeforeTheAppEnds() {
        val file = File(Files.createTempDirectory("crash").toFile(), "events.log")
        val log = DebugLog(file)
        var thrown: Throwable? = null
        Thread {
            try {
                error("The queue was empty")
            } catch (
                error: IllegalStateException
            ) {
                thrown =
                    error
            }
        }.apply {
            start()
            join()
        }
        log.crash(IllegalArgumentException("Bad song", thrown))
        val written = file.readText()
        assertTrue(
            "The line is written before crash returns: $written",
            written.startsWith("ERROR\t")
        )
        val entry = log.entries().single()
        assertEquals(DebugLog.Category.ERROR, entry.category)
        assertTrue(
            entry.text,
            entry.text.startsWith(
                "${Fault.CRASH.text}: java.lang.IllegalArgumentException (Bad song) > java.lang.IllegalStateException (The queue was empty)"
            )
        )
    }
}
