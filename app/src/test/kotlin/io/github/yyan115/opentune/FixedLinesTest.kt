package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every fault that the next release lists as fixed has a test that fails while the fault is there.
 * The test carries the line of the changelog in a comment, `// Fixes: <line>`, so that the line and
 * its proof cannot drift apart. The check of a pull request runs these tests of the unit tests on
 * the code of main, where they must fail, see `scripts/regression_proof.sh`.
 */
class FixedLinesTest {
    private val unreleased = File(
        "../CHANGELOG.md"
    ).readText().substringAfter("## [Unreleased]").substringBefore("\n## [")
    private val fixed = unreleased.substringAfter("### Fixed", "").substringBefore("\n### ").lines()
        .filter { it.startsWith("- ") }.map { it.removePrefix("- ").trim() }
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

    @Test fun everyFixedLineOfTheNextReleaseHasATest() {
        val untested = fixed.filter { line -> markers.none { it.first == line } }
        assertTrue(
            "These lines under Fixed have no test marked with // Fixes: <line>: $untested",
            untested.isEmpty()
        )
    }

    @Test fun everyMarkerNamesALineOfTheChangelog() {
        // A marker that names no line of the changelog was left behind by an edit of the line, and
        // the proof no longer counts.
        val all = File("../CHANGELOG.md").readLines().filter {
            it.startsWith("- ")
        }.map { it.removePrefix("- ").trim() }.toSet()
        val stray = markers.filter { it.first !in all }
        assertTrue("These markers name no line of the changelog: $stray", stray.isEmpty())
    }
}
