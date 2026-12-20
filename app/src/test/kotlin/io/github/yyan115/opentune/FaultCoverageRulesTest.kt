package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.Fault
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The list of faults is the list of what can go wrong, and every entry of it is in use and has a test. A fault that the code never writes is a
 * dead entry, and a fault that no test causes is a promise that nothing checks. A test that names a fault causes it in the code of the app and
 * reads its line in the log.
 */
class FaultCoverageRulesTest {
    // The tests of the log itself write faults to check the shape of a line. They cause no fault of the app, so they do not count here.
    private val ofTheLog =
        setOf("FaultCoverageRulesTest.kt", "DebugLogTest.kt", "LogStyleRulesTest.kt")
    private fun sources(folder: String) = File(folder).walkTopDown()
        .filter {
            (it.extension == "kt" || it.extension == "java") && it.name !in ofTheLog
        }.map { it.readText() }.joinToString("\n")
    private val main = sources("src/main")
    private val tests = sources("src/test") + sources("src/androidTest")

    @Test fun everyFaultIsWrittenByTheCode() {
        val unused = Fault.entries.filter {
            !Regex("""\bFault\.${it.name}\b""").containsMatchIn(main)
        }
        assertTrue(
            "These faults are never written, remove them or write them where they happen: $unused",
            unused.isEmpty()
        )
    }

    @Test fun everyFaultHasATestThatCausesIt() {
        val untested = Fault.entries.filter {
            !Regex("""\bFault\.${it.name}\b""").containsMatchIn(tests)
        }
        assertTrue(
            "These faults have no test that causes them and reads their line: $untested",
            untested.isEmpty()
        )
    }

    @Test fun aFaultTestDoesNotWriteTheLineItReads() {
        // A test that writes the fault itself proves nothing about the app, so a test outside those of the log may read faults but never write one.
        val writes = listOf("src/test", "src/androidTest").flatMap { root ->
            File(root).walkTopDown().filter {
                it.extension == "kt" && it.name !in ofTheLog
            }.flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (Regex(
                            """\.fault\(\s*(io\.github\.yyan115\.opentune\.data\.)?Fault\."""
                        ).containsMatchIn(line)
                    ) {
                        "${file.name}:${index + 1}"
                    } else {
                        null
                    }
                }
            }.toList()
        }
        assertTrue("These tests write a fault themselves: $writes", writes.isEmpty())
    }
}
