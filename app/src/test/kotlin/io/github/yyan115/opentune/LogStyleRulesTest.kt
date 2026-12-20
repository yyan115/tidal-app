package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.data.Fault
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lines of the debug log read like the log of an app: short, factual and in one style, a subject and then the details after a colon. A line
 * about a song names the song first, so its words never hold the song. These rules read every line that the code writes.
 */
class LogStyleRulesTest {
    private val sources = File("src/main/kotlin").walkTopDown().filter {
        it.extension == "kt"
    }.toList()

    /** Calls that write a line: the words of the line are the first text in the call. The call may be broken over lines. */
    private val call = Regex(
        """(?:debugLog\??\s*\.\s*add|log\s*\.\s*add|log\(\)\s*\.\s*add|\bnote|\badd)\s*\(\s*""" +
            """(?:[A-Za-z.]*Category\.\w+,\s*|PLAYER,\s*|QUEUE,\s*|AUDIO,\s*|track,\s*)?""" +
            """(?:if \([^)]*\)\s*)?"((?:[^"\\]|\\.)*)""""
    )
    private val faultCall = Regex("""\.fault\(\s*Fault\.\w+,\s*"((?:[^"\\]|\\.)*)"""")
    private val acronyms =
        listOf(
            "TIDAL", "USB", "AI", "GET", "POST", "PUT", "DELETE", "Android", "Wi-Fi", "Data Saver"
        )
    private val banned =
        listOf(
            "the usual way", " so ", "asked by a button", "which can pass", "which stays",
            "the app says so", "please", "!", "Android asks", "trying the song again",
            "will run again", "{song}", "DebugLog.SONG", "the listener", "for a moment",
            "of Android"
        )

    private data class Line(val where: String, val words: String)

    private fun lines(): List<Line> = sources.flatMap { file ->
        val code = SourceText.code(file.readText())
        (call.findAll(code) + faultCall.findAll(code)).map {
            Line(
                "${file.name}:${SourceText.lineAt(code, it.range.first)}",
                it.groupValues[1].replace(Regex("""\s*\n\s*"""), "")
            )
        }.toList()
    }

    @Test fun theRulesFindTheLinesOfTheLog() {
        assertTrue(
            "Only ${lines().size} lines found: the pattern of a call is out of date",
            lines().size >= 60
        )
    }

    @Test fun everyLineStartsWithASmallLetterAValueOrAName() {
        val wrong = lines().filter { line ->
            val first = line.words.firstOrNull() ?: return@filter false
            !(
                first.isLowerCase() || first.isDigit() || first == '$' ||
                    acronyms.any(line.words::startsWith)
                )
        }
        assertTrue("These lines start like a sentence: $wrong", wrong.isEmpty())
    }

    @Test fun noLineEndsWithAFullStop() {
        val wrong = lines().filter { it.words.endsWith(".") }
        assertTrue("These lines end with a full stop: $wrong", wrong.isEmpty())
    }

    @Test fun noLineHoldsFillerOrTheWordsOfAStory() {
        val wrong = lines().mapNotNull { line ->
            banned.firstOrNull { line.words.contains(it) }?.let { "$line holds \"$it\"" }
        }
        assertTrue("Write the fact, not the story: $wrong", wrong.isEmpty())
    }

    @Test fun theFixedWordsOfALineAreShort() {
        val wrong = lines().filter {
            it.words.replace(Regex("""\$\{[^}]*\}|\$\w+"""), "").length >
                90
        }
        assertTrue("These lines are too long: $wrong", wrong.isEmpty())
    }

    @Test fun everyFaultIsAShortSubjectInTheSameStyle() {
        val wrong = Fault.entries.filter { fault ->
            val first = fault.text.first()
            !(first.isLowerCase() || first.isDigit() || acronyms.any(fault.text::startsWith)) ||
                fault.text.endsWith(".") ||
                fault.text.length > 45 ||
                banned.any(fault.text::contains)
        }
        assertTrue("These faults break the style: $wrong", wrong.isEmpty())
    }

    @Test fun noFaultTextIsUsedTwice() {
        val twice = Fault.entries.groupBy { it.text }.filterValues { it.size > 1 }.keys
        assertTrue(
            "Two faults share a text, so the log cannot tell them apart: $twice",
            twice.isEmpty()
        )
    }
}
