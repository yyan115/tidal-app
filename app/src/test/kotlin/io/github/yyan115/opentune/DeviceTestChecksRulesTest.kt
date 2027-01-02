package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Rules for what the checks of the device tests read and judge. */
class DeviceTestChecksRulesTest {
    private val tests = File(
        "src/androidTest/kotlin/io/github/yyan115/opentune"
    ).walkTopDown().filter { it.extension == "kt" }.toList()

    /**
     * Android counts all that is made while it collects as held, so one reading in thousands
     * failed the download of 10,000 songs, between readings that were far under the limit. The
     * device tests read the heap through HeldMemory. LongPlayMeasure notes the heap for the report
     * of the long play, and no rule of the long play judges that number.
     */
    @Test fun aDeviceTestReadsTheHeapThroughOnePlace() {
        val reads = Regex("""\b(totalMemory|freeMemory)\(\)""")
        val readers = tests.filter { reads.containsMatchIn(SourceText.code(it.readText())) }
        assertEquals(
            listOf("HeldMemory.kt", "LongPlayMeasure.kt"),
            readers.map { it.name }.sorted()
        )
        val rules = File("src/sharedTest/kotlin/io/github/yyan115/opentune/LongPlayRules.kt")
        assertFalse("java_kb" in SourceText.code(rules.readText()))
    }
}
