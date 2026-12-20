package io.github.yyan115.opentune.core

/**
 * Rule tests read the Kotlin sources as text. The formatter decides where a line breaks, so a rule
 * must not depend on that: these functions give the text without whitespace, the code without its
 * comments, and the calls that a source holds, each as one piece of text.
 */
object SourceText {
    /**
     * [text] without any whitespace, and without the comma before a closing bracket, so that two
     * layouts of the same code give the same text.
     */
    fun squeeze(text: String): String = text.filterNot(Char::isWhitespace).replace(",)", ")")

    /** Whether [text] holds [needle], whatever the line breaks and the spaces. */
    fun holds(text: String, needle: String): Boolean = squeeze(text).contains(squeeze(needle))

    /** The line of the character at [index] of [text], counted from 1. */
    fun lineAt(text: String, index: Int): Int = text.take(index).count { it == '\n' } + 1

    /**
     * [text] without its comments. The line breaks stay, so that a line number is still the line of
     * the source.
     */
    fun code(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val literal = literalEnd(text, i)
            if (literal > 0) {
                out.append(text, i, literal)
                i = literal
            } else if (text.startsWith("//", i)) {
                while (i < text.length && text[i] != '\n') i++
            } else if (text.startsWith("/*", i)) {
                var depth = 0
                while (i < text.length) {
                    if (text.startsWith("/*", i)) {
                        depth++
                        i += 2
                    } else if (text.startsWith("*/", i)) {
                        depth--
                        i += 2
                        if (depth == 0) break
                    } else {
                        if (text[i] == '\n') out.append('\n')
                        i++
                    }
                }
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
    }

    /**
     * A call or a declaration in a source: the line where it starts and its text, from its name to
     * the bracket that closes it.
     */
    class Found(val line: Int, val text: String) {
        val squeezed: String get() = squeeze(text)
        override fun toString() = "$line: ${text.lines().first().trim()}"
    }

    /**
     * Every call of [name], a regular expression for the name that is not part of a longer name, in
     * [code] (see [code]). With [withBlock] the lambda after the brackets belongs to the call.
     */
    fun find(code: String, name: String, withBlock: Boolean = false): List<Found> =
        Regex("(?<![A-Za-z0-9_])(?:$name)\\s*\\(").findAll(code).map { match ->
            val open = match.range.last
            var end = closing(code, open)
            if (withBlock) {
                var next = end + 1
                while (next < code.length && code[next].isWhitespace()) next++
                if (next < code.length && code[next] == '{') end = closing(code, next)
            }
            Found(lineAt(code, match.range.first), code.substring(match.range.first, end + 1))
        }.toList()

    /** The index of the bracket that closes the one at [open], or the end of the text. */
    private fun closing(code: String, open: Int): Int {
        val up = code[open]
        val down = if (up == '(') ')' else '}'
        var depth = 0
        var i = open
        while (i < code.length) {
            val literal = literalEnd(code, i)
            if (literal > 0) {
                i = literal
                continue
            }
            if (code[i] == up) {
                depth++
            } else if (code[i] == down && --depth == 0) {
                return i
            }
            i++
        }
        return code.length - 1
    }

    /**
     * The end of the string or character literal that starts at [start], or -1 when none starts
     * there.
     */
    private fun literalEnd(text: String, start: Int): Int {
        if (text.startsWith("\"\"\"", start)) {
            var i = start + 3
            while (i < text.length) {
                if (text.startsWith("\"\"\"", i)) {
                    while (i < text.length && text[i] == '"') i++
                    return i
                }
                i = if (text.startsWith("\${", i)) templateEnd(text, i + 2) else i + 1
            }
            return text.length
        }
        if (text[start] == '"') {
            var i = start + 1
            while (i < text.length) {
                when {
                    text[i] == '\\' -> i += 2
                    text[i] == '"' -> return i + 1
                    text.startsWith("\${", i) -> i = templateEnd(text, i + 2)
                    else -> i++
                }
            }
            return text.length
        }
        if (text[start] == '\'') {
            var i = start + 1
            while (i < text.length) {
                when (text[i]) {
                    '\\' -> i += 2
                    '\'' -> return i + 1
                    else -> i++
                }
            }
            return text.length
        }
        return -1
    }

    /** The end of the expression of a template, from the index after its opening brace. */
    private fun templateEnd(text: String, from: Int): Int {
        var depth = 1
        var i = from
        while (i < text.length) {
            val literal = literalEnd(text, i)
            if (literal > 0) {
                i = literal
                continue
            }
            if (text[i] == '{') {
                depth++
            } else if (text[i] == '}' && --depth == 0) {
                return i + 1
            }
            i++
        }
        return text.length
    }
}
