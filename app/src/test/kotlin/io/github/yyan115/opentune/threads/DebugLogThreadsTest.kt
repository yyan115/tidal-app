package io.github.yyan115.opentune.threads

import io.github.yyan115.opentune.data.DebugLog
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicInteger
import org.junit.AfterClass
import org.junit.Test

/**
 * The debug log is called from every thread of the app and writes on a thread of its own. What a
 * thread reads holds the lines that it added before, and the lines of a thread keep their order.
 * The log is so short here that it is cut again and again while the threads add to it, and it keeps
 * the newest lines. The specification is a list. Stress testing runs this log. Model checking does
 * not: the thread of the log is not one of the threads of the scenario, and Lincheck reports the
 * run as hung when a call waits for it.
 */
class DebugLogThreadsTest {
    /** What the log must be: the newest lines in the order of the calls, one thread at a time. */
    class Sequential {
        private val lines = mutableListOf<String>()
        fun add(n: Int) {
            lines += "line $n"
            if (lines.size > LINES) lines.removeAt(0)
        }
        fun entries(): List<String> = lines.toList()
    }

    private val calls = listOf(
        Call<DebugLog, Sequential>("add(1)", { it.add(DebugLog.Category.APP, "line 1") }) {
            it.add(1)
        },
        Call("add(2)", { it.add(DebugLog.Category.APP, "line 2") }) { it.add(2) },
        Call("add(3)", { it.add(DebugLog.Category.APP, "line 3") }) { it.add(3) },
        Call("entries()", { log -> log.entries().map { it.text } }) { it.entries() },
        Call("entries() again", { log -> log.entries().map { it.text } }) { it.entries() }
    )

    @Test fun stress() {
        val scenarios = ThreadHistories.scenarios(calls, ThreadHistories.count(SCENARIOS))
        ThreadHistories.check(
            scenarios,
            INVOCATIONS,
            create = {
                val file = File(folder, "events-${count.incrementAndGet()}.log")
                DebugLog(file, LINES * BYTES_OF_A_LINE, now = { 0L })
            },
            specification = { Sequential() },
            // The thread of the log ends with the check, so that a run of thousands of logs leaves
            // none.
            close = { log ->
                val writer = DebugLog::class.java.getDeclaredField("writer")
                writer.isAccessible = true
                (writer.get(log) as ExecutorService).shutdown()
            }
        )
    }

    companion object {
        private val folder = Files.createTempDirectory("debug-log-threads").toFile()
        private val count = AtomicInteger()
        private const val LINES = 3
        private const val BYTES_OF_A_LINE = 13
        private const val SCENARIOS = 8
        private const val INVOCATIONS = 100

        @JvmStatic
        @AfterClass
        fun clean() {
            folder.deleteRecursively()
        }
    }
}
