package io.github.yyan115.opentune.core

import org.xml.sax.SAXException

/**
 * The door for an XML text that comes from outside the app, the DASH manifest inside an answer of
 * TIDAL. The parser of Android builds the tree of elements by recursion, so a text with thousands
 * of open tags ends in a StackOverflowError, which no reader catches. A text that passes the door
 * nests no deeper than [MAX_DEPTH]. One that does not pass ends in a [SAXException], which the
 * reader already treats as a manifest that cannot be used. OutsideJson does the same for JSON.
 */
object OutsideXml {
    /**
     * The deepest nesting that passes. A manifest of MPEG-DASH nests at most seven elements, from
     * MPD down to a segment of a timeline. The limit is more than four times that.
     */
    const val MAX_DEPTH = 32

    /**
     * Throws a [SAXException] when [text] nests deeper than [MAX_DEPTH]. The check reads [text]
     * once and copies nothing. A tag or a comment that has no end is left to the parser, which
     * refuses it. A declaration such as a DOCTYPE is refused here, because a manifest holds none.
     */
    fun requireShallow(text: String) {
        var depth = 0
        var at = text.indexOf('<')
        while (at >= 0) {
            val next = when {
                text.startsWith("<!--", at) -> endAfter(text, "-->", at + 4)

                text.startsWith("<![CDATA[", at) -> endAfter(text, "]]>", at + 9)

                text.startsWith("<?", at) -> endAfter(text, "?>", at + 2)

                text.startsWith("</", at) -> {
                    if (depth > 0) depth--
                    endAfter(text, ">", at + 2)
                }

                text.startsWith("<!", at) -> throw SAXException("The text holds a declaration.")

                else -> {
                    val end = endOfTag(text, at + 1)
                    if (!text.startsWith("/>", end - 2) && ++depth > MAX_DEPTH) {
                        throw SAXException("The text nests deeper than $MAX_DEPTH levels.")
                    }
                    end
                }
            }
            at = text.indexOf('<', next)
        }
    }

    /** The index after the first [end] from [from], or the end of [text] when it has none. */
    private fun endAfter(text: String, end: String, from: Int): Int {
        val found = text.indexOf(end, from)
        return if (found < 0) text.length else found + end.length
    }

    /**
     * The index after the sign that closes the tag, which starts before [from]. A quoted value may
     * hold the sign.
     */
    private fun endOfTag(text: String, from: Int): Int {
        var at = from
        while (at < text.length) {
            val sign = text[at]
            if (sign == '>') return at + 1
            at = if (sign == '"' || sign == '\'') {
                val close = text.indexOf(sign, at + 1)
                if (close < 0) return text.length
                close + 1
            } else {
                at + 1
            }
        }
        return text.length
    }
}
