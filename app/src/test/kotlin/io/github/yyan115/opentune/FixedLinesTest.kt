package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every fault that is repaired and not released has a test that fails while the fault is there.
 * The faults stand in scripts/fixed_faults.txt, and the test carries its fault in a comment,
 * `// Fixes: <fault>`, so that the two cannot drift apart. The check of a pull request runs these
 * tests of the unit tests on the code of main, where they must fail, see
 * `scripts/regression_proof.sh`.
 */
class FixedLinesTest {
    private val faults = File("../scripts/fixed_faults.txt").readLines()
    private val unreleased = faults.dropWhile { it != "## [Unreleased]" }.drop(1)
        .takeWhile { !it.startsWith("## [") }.mapNotNull(::fault)
    private val markers = listOf(
        "src/test",
        "src/androidTest",
        "../core/src/test"
    ).flatMap { root ->
        File(root).walkTopDown().filter {
            it.extension == "kt" && it.name != "FixedLinesTest.kt"
        }.flatMap { file ->
            file.readLines().mapNotNull { line ->
                line.trim().takeIf {
                    it.startsWith("// Fixes: ")
                }?.removePrefix("// Fixes: ")?.let {
                    it to
                        file.name
                }
            }
        }.toList()
    }

    /** The fault of a line of the list, which a tab and a line of the changelog can follow. */
    private fun fault(line: String) =
        line.substringBefore('\t').takeIf { it.isNotBlank() && !it.startsWith("#") }

    @Test fun everyFixedLineOfTheNextReleaseHasATest() {
        val untested = unreleased.filter { line -> markers.none { it.first == line } }
        assertTrue(
            "These faults have no test marked with // Fixes: <fault>: $untested",
            untested.isEmpty()
        )
    }

    @Test fun everyMarkerNamesAFaultOrALineOfTheChangelog() {
        // A marker that names neither was left behind by an edit of the line, and the proof no
        // longer counts.
        val changelog = File("../CHANGELOG.md").readLines().filter {
            it.startsWith("- ")
        }.map { it.removePrefix("- ").trim() }
        val all = (changelog + faults.mapNotNull(::fault)).toSet()
        val stray = markers.filter { it.first !in all }
        assertTrue("These markers name no fault: $stray", stray.isEmpty())
    }
}
