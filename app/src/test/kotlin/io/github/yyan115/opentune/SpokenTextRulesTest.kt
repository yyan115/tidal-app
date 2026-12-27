package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A screen reader speaks the description of an element, its state and the label of its action,
 * in the language of the listener. So each of them comes from a string resource, which the
 * translations replace, and never from a literal in the code. A value that only a test needs
 * goes into a key of its own (see VideoStateKey) and never into a spoken property.
 */
class SpokenTextRulesTest {
    private val files = File("src/main/kotlin").walkTopDown().filter {
        it.extension == "kt"
    }.toList()

    /** The spoken properties and parameters that a call or a block assigns by name. */
    private val named = Regex(
        """(?<![A-Za-z0-9_])(stateDescription|contentDescription|onClickLabel|paneTitle)\s*=(?!=)"""
    )

    /** The places of [source] where a spoken text is a literal, as lines with the text. */
    private fun literals(source: String): List<String> {
        val code = SourceText.code(source)
        val found = mutableListOf<Pair<Int, String>>()
        named.findAll(code).forEach { match ->
            val from = match.range.last + 1
            if ('"' in code.substring(from, expressionEnd(code, from))) {
                found += SourceText.lineAt(code, match.range.first) to match.value
            }
        }
        SourceText.find(code, "CustomAccessibilityAction").forEach { call ->
            if ('"' in firstArgument(call.text)) found += call.line to "CustomAccessibilityAction"
        }
        SourceText.find(code, "Icon|Image").forEach { call ->
            if ('"' in secondArgument(call.text)) found += call.line to "the description of an icon"
        }
        return found.sortedBy { it.first }.map { "${it.first}: ${it.second}" }
    }

    /**
     * The end of the expression that starts at [from]: a comma or a closing bracket of the
     * enclosing code, or a line break after which the expression does not go on.
     */
    private fun expressionEnd(code: String, from: Int): Int {
        var depth = 0
        var i = from
        while (i < code.length && code[i].isWhitespace()) i++
        while (i < code.length) {
            val c = code[i]
            when {
                c == '"' -> return i + 1
                c in "([{" -> depth++
                c in ")]}" -> if (--depth < 0) return i
                c == ',' && depth == 0 -> return i
                c == '\n' && depth == 0 && !goesOn(code.substring(i).trimStart()) -> return i
            }
            i++
        }
        return code.length
    }

    private val continuation = Regex("""^(else\b|\.|\+|\?:|&&|\|\||:)""")

    private fun goesOn(rest: String) = continuation.containsMatchIn(rest)

    private fun firstArgument(call: String) = call.substring(call.indexOf('(') + 1).let {
        it.substring(0, expressionEnd(it, 0))
    }

    private fun secondArgument(call: String): String {
        val args = call.substring(call.indexOf('(') + 1)
        val comma = expressionEnd(args, 0)
        return if (comma < args.length && args[comma] == ',') {
            args.substring(comma + 1).let { it.substring(0, expressionEnd(it, 0)) }
        } else {
            ""
        }
    }

    /**
     * The texts of [source] without a word that a screen reader can reach. It stops at each text on
     * the screen, unless the text or an element around it clears what a screen reader is told. An
     * empty text takes no room, so nothing stops there.
     */
    private fun wordless(source: String): List<String> {
        val code = SourceText.code(source)
        val elements = SourceText.find(code, "[A-Z]\\w*").map { "clearAndSetSemantics" in it.text }
        val silent = SourceText.find(code, "[A-Z]\\w*", withBlock = true)
            .filterIndexed { index, _ -> elements[index] }
        return SourceText.find(code, "Text|BasicText").filter { text ->
            blank.containsMatchIn(text.text) && silent.none {
                text.line in it.line..it.line + it.text.count { c -> c == '\n' } &&
                    text.text in it.text
            }
        }.map { "${it.line}: ${it.text}" }
    }

    /** A text whose first argument starts with a literal that holds only spaces. */
    private val blank = Regex("""^\w+\([^,"]*"\s+"""")

    @Test fun theSourcesAreFound() {
        assertTrue("Found ${files.size} files", files.size > 50)
        val places = files.sumOf { named.findAll(SourceText.code(it.readText())).count() }
        assertTrue("Found $places places that set a spoken text by name", places > 10)
    }

    // Fixes the kind (rule): Screen reader reading a changing position text over a playing video
    @Test fun noSpokenTextIsALiteral() {
        val bad = files.associate { it.name to literals(it.readText()) }.filterValues {
            it.isNotEmpty()
        }
        assertTrue(
            "These places give a literal to a screen reader. Use a string resource, or for a " +
                "value that only a test reads, a key of its own: $bad",
            bad.isEmpty()
        )
    }

    // Fixes the kind (rule): Empty line in the debug log at which TalkBack stopped
    @Test fun noTextWithoutAWordIsReadByAScreenReader() {
        val bad = files.associate { it.name to wordless(it.readText()) }.filterValues {
            it.isNotEmpty()
        }
        assertTrue("Clear the semantics of these texts, which hold no word: $bad", bad.isEmpty())
    }

    @Test fun aTextWithoutAWordIsFoundUnlessItIsSilent() {
        val sample = """
            Text(" ", style = style)
            Text(line.ifEmpty { " " }, Modifier.padding(2.dp))
            Column(Modifier.clearAndSetSemantics { }) { Icon(OpenTuneIcons.Add, null) }
            Column { Text(text = " ") }
            Text(if (name.isEmpty()) "" else name, Modifier.testTag(" "))
            Text(" ", Modifier.clearAndSetSemantics { })
            Box(Modifier.clearAndSetSemantics { }) { Item(text = { Text(" ") }) }
        """.trimIndent()
        assertEquals(listOf("1", "2", "4"), wordless(sample).map { it.substringBefore(':') })
    }

    // Fixes: Screen reader reading a changing position text over a playing video
    @Test fun theVideoOverlayHasNoStateDescription() {
        for (name in listOf("VideoPlayer.kt", "VideoPage.kt")) {
            val video = SourceText.code(files.first { it.name == name }.readText())
            assertTrue("$name has a state description", "stateDescription" !in video)
        }
    }

    @Test fun aLiteralInEachKindOfPlaceIsFound() {
        val sample = """
            Modifier.semantics { stateDescription = "position=$1 playing=$2" }
            Modifier.semantics { contentDescription = if (on) label else "Off" }
            Modifier.clickable(onClickLabel = "Open") {}
            Icon(OpenTuneIcons.Add, "Add", Modifier.size(2.dp))
            CustomAccessibilityAction("Remove") { true }
        """.trimIndent()
        assertEquals(5, literals(sample).size)
    }

    @Test fun aResourceACommentAndAMissingDescriptionAreNotFound() {
        val sample = """
            // contentDescription = "Play"
            Modifier.semantics { contentDescription = name }
            Modifier.semantics { stateDescription = if (on) one else two }
            Icon(OpenTuneIcons.Add, null, Modifier.testTag("add"))
            Icon(OpenTuneIcons.Add, stringResource(R.string.add))
            CustomAccessibilityAction(label) { true }
            Modifier.semantics { contentDescription = name }.testTag("tag")
        """.trimIndent()
        assertEquals(emptyList<String>(), literals(sample))
    }
}
