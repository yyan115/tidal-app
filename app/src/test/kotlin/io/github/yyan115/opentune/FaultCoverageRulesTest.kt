package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.Fault
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The list of faults is the list of what can go wrong, and every entry of it is in use and has a test. A fault that the code never writes is a
 * dead entry, and a fault that no test causes is a promise that nothing checks. A test that names a fault causes it and reads its line in the log.
 */
class FaultCoverageRulesTest {
    private fun sources(folder: String) = File(folder).walkTopDown()
        .filter { (it.extension == "kt" || it.extension == "java") && it.name != "FaultCoverageRulesTest.kt" }.map { it.readText() }.joinToString("\n")
    private val main = sources("src/main")
    private val tests = sources("src/test") + sources("src/androidTest")

    @Test fun everyFaultIsWrittenByTheCode() {
        val unused = Fault.entries.filter { !Regex("""\bFault\.${it.name}\b""").containsMatchIn(main) }
        assertTrue("These faults are never written, remove them or write them where they happen: $unused", unused.isEmpty())
    }

    @Test fun everyFaultHasATestThatCausesIt() {
        val untested = Fault.entries.filter { !Regex("""\bFault\.${it.name}\b""").containsMatchIn(tests) }
        assertTrue("These faults have no test that causes them and reads their line: $untested", untested.isEmpty())
    }

    @Test fun aFaultTestDoesNotWriteTheLineItReads() {
        // A test that writes the fault itself proves nothing about the app, so a test may read faults but never write one.
        val writes = File("src/androidTest").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line -> if (Regex("""debugLog\.fault\(""").containsMatchIn(line)) "${file.name}:${index + 1}" else null }
        }.toList()
        assertTrue("These tests write a fault themselves: $writes", writes.isEmpty())
    }
}
