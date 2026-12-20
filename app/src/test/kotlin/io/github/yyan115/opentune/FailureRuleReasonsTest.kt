package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A failure that the app catches is written to the debug log, see the Lint rules of `lint-rules`. A
 * place that keeps a failure to itself says why in the same line as the exception to the rule, so
 * that a reader can judge it. An annotation turns a rule off without a reason, so it is not used
 * for these rules.
 */
class FailureRuleReasonsTest {
    private val rules = listOf("SilentCatch", "SilentRunCatching", "ErrorWithoutFault", "LostCause")
    private val files = listOf("src/main", "src/debug", "../core/src/main").flatMap { root ->
        File(root).walkTopDown().filter { it.extension == "kt" }.toList()
    }
    private val lines = files.flatMap { file ->
        file.readLines().mapIndexed { index, line -> Triple(file.name, index + 1, line) }
    }

    @Test fun everyExceptionToTheRulesGivesItsReason() {
        val bare = lines.filter { (_, _, line) ->
            rules.any { rule -> "noinspection $rule" in line }
        }
            .filterNot { (_, _, line) ->
                Regex(
                    """//noinspection (${rules.joinToString("|")}): \S.{19,}"""
                ).containsMatchIn(line)
            }
            .map { (file, number, _) -> "$file:$number" }
        assertTrue(
            "These exceptions to the failure rules give no reason of at least 20 characters: $bare",
            bare.isEmpty()
        )
    }

    @Test fun noAnnotationTurnsTheRulesOff() {
        // The names of the rules may stand on lines of their own, so the whole text of a file is
        // read.
        val annotation = Regex("""@(file:)?Suppress(Lint)?\([^)]*(${rules.joinToString("|")})""")
        val annotated = files.flatMap { file ->
            val text = file.readText()
            annotation.findAll(text).map {
                "${file.name}:${SourceText.lineAt(text, it.range.first)}"
            }.toList()
        }
        assertTrue(
            "These annotations turn a failure rule off without a reason: $annotated",
            annotated.isEmpty()
        )
    }

    @Test fun theAppAndCoreRunTheRulesAndTheCheckRunsBoth() {
        listOf("build.gradle.kts", "../core/build.gradle.kts").forEach { file ->
            assertTrue(
                "$file checks its code with the rules of lint-rules",
                "lintChecks(project(\":lint-rules\"))" in File(file).readText()
            )
        }
        val check = File("../.github/workflows/check.yml").readText()
        assertTrue(
            "The check runs Lint on core and on the app",
            ":core:lint" in check && ":app:lintDebug" in check
        )
    }
}
