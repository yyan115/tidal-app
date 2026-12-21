package io.github.yyan115.opentune.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The door for every JSON text that comes from outside the app: an answer of TIDAL, the manifest
 * inside it, an answer of a scrobbling server or of the update check. The parser of Android reads
 * nested arrays and objects by recursion, so a text with thousands of open brackets ends in a
 * StackOverflowError. That is an Error and not an Exception, so no reader catches it and the app
 * stops. A text that passes the door nests no deeper than [MAX_DEPTH], so that any parser can read
 * it, and a text that does not pass ends in a [JSONException], which the readers already treat as
 * an answer that cannot be used.
 *
 * A rule test (OutsideJsonRulesTest) fails for a call of a JSON parser that does not go through
 * the door and is not on its list of texts that the app wrote itself.
 */
object OutsideJson {
    /**
     * The deepest nesting that passes. The deepest real answer in the fixtures, a page of an album
     * or an artist, nests 11 levels. The limit is about six times that, so that a richer answer of
     * TIDAL still passes, and it is far below what any parser reads.
     */
    const val MAX_DEPTH = 64

    private const val TOO_DEEP = "The text nests deeper than $MAX_DEPTH levels."
    private const val HEX_DIGITS = 4
    private const val ESCAPED = "\"\\/bfnrt"
    private val BYTE_ORDER_MARK = Char(0xFEFF)

    /** The object in [text], or a [JSONException] when [text] is no object or nests too deeply. */
    fun jsonObject(text: String): JSONObject {
        requireShallow(text)
        return JSONObject(text)
    }

    /** The array in [text], or a [JSONException] when [text] is no array or nests too deeply. */
    fun jsonArray(text: String): JSONArray {
        requireShallow(text)
        return JSONArray(text)
    }

    /**
     * Throws a [JSONException] when [text] nests deeper than [MAX_DEPTH]. The check reads [text]
     * once and copies nothing.
     *
     * Only the signs that JSON has outside its strings are accepted: brackets, colons, commas,
     * spaces, strings with the escapes of JSON, and words such as numbers and true. The parser of
     * Android is more generous. It reads comments, strings in single quotes and words that hold a
     * quote, and a text could use those to hide brackets from this check while the parser still
     * counts them. A text with any of these is refused as well. It is no JSON, and the parsers do
     * not read it as the same value in each version of Android.
     */
    fun requireShallow(text: String) {
        var depth = 0
        var at = if (text.startsWith(BYTE_ORDER_MARK)) 1 else 0
        while (at < text.length) {
            val sign = text[at]
            at = when {
                sign == '"' -> endOfString(text, at + 1)

                sign == '{' || sign == '[' -> {
                    if (++depth > MAX_DEPTH) throw JSONException(TOO_DEEP)
                    at + 1
                }

                sign == '}' || sign == ']' -> {
                    if (depth > 0) depth--
                    at + 1
                }

                sign in " \n\r\t,:" -> at + 1

                isWordSign(sign) -> endOfWord(text, at)

                else -> throw JSONException("The text holds a sign that JSON does not allow.")
            }
        }
    }

    private fun isWordSign(sign: Char) =
        sign in 'a'..'z' || sign in 'A'..'Z' || sign in '0'..'9' || sign in "-+."

    private fun isHexDigit(sign: Char) = sign in '0'..'9' || sign in 'a'..'f' || sign in 'A'..'F'

    /** The index after the word that starts at [start]. A quote may not follow it directly. */
    private fun endOfWord(text: String, start: Int): Int {
        var at = start
        while (at < text.length && isWordSign(text[at])) at++
        if (at < text.length && text[at] == '"') {
            throw JSONException("A word of the text is followed by a quote.")
        }
        return at
    }

    /**
     * The index after the string that starts before [start], or the end of [text] when it has no
     * end, which the parser refuses. A backslash hides the sign after it, so an escaped quote does
     * not end the string.
     */
    private fun endOfString(text: String, start: Int): Int {
        var at = start
        while (at < text.length) {
            when (text[at]) {
                '"' -> return at + 1
                '\\' -> at = endOfEscape(text, at + 1)
                else -> at++
            }
        }
        return at
    }

    /** The index after the escape that starts at [start], the sign after its backslash. */
    private fun endOfEscape(text: String, start: Int): Int {
        if (start >= text.length) return start
        if (text[start] in ESCAPED) return start + 1
        val end = start + 1 + HEX_DIGITS
        if (text[start] != 'u' || end > text.length || (start + 1 until end).any {
                !isHexDigit(text[it])
            }
        ) {
            throw JSONException("The text holds an escape that JSON does not allow.")
        }
        return end
    }
}
