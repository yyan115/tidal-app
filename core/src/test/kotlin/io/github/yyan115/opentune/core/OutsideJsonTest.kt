package io.github.yyan115.opentune.core

import java.io.File
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OutsideJsonTest {
    private val limit = OutsideJson.MAX_DEPTH
    private val bs = "\\"

    private fun arrays(depth: Int) = "[".repeat(depth) + "]".repeat(depth)
    private fun objects(depth: Int) = "{\"a\":".repeat(depth) + "1" + "}".repeat(depth)

    private fun refused(text: String) {
        assertThrows(JSONException::class.java) { OutsideJson.requireShallow(text) }
    }

    @Test fun aTextAtTheLimitPassesAndOneDeeperIsRefused() {
        OutsideJson.requireShallow(arrays(limit))
        refused(arrays(limit + 1))
        OutsideJson.requireShallow(objects(limit))
        refused(objects(limit + 1))
        OutsideJson.requireShallow("[{\"a\":".repeat(limit / 2) + "1" + "}]".repeat(limit / 2))
        refused("[{\"a\":".repeat(limit / 2 + 1) + "1" + "}]".repeat(limit / 2 + 1))
    }

    @Test fun theParsedValuesAreThoseOfTheParser() {
        assertEquals(1, OutsideJson.jsonObject("""{"a":[1,2,{"b":"c"}]}""").getJSONArray("a")[0])
        assertEquals(3, OutsideJson.jsonArray("""[1, 2, 3]""").length())
        assertThrows(JSONException::class.java) {
            val _ = OutsideJson.jsonObject(objects(limit + 1))
        }
        assertThrows(JSONException::class.java) { val _ = OutsideJson.jsonArray(arrays(limit + 1)) }
    }

    @Test fun aTextThatHasNoEndIsLeftToTheParser() {
        for (open in listOf("[", "{\"a\":")) {
            OutsideJson.requireShallow(open.repeat(limit))
            refused(open.repeat(200_000))
        }
        assertThrows(JSONException::class.java) { val _ = OutsideJson.jsonObject("{\"a\":\"[[[[") }
        assertThrows(JSONException::class.java) { val _ = OutsideJson.jsonObject("") }
    }

    @Test fun bracketsInsideStringsDoNotCount() {
        OutsideJson.requireShallow("[\"" + "[".repeat(10_000) + "\"]")
        val key = "{".repeat(10_000)
        OutsideJson.requireShallow("{\"" + key + "\":\"" + "]".repeat(10_000) + "\"}")
        assertEquals("[[[", OutsideJson.jsonObject("""{"a":"[[["}""").getString("a"))
    }

    @Test fun anEscapedQuoteDoesNotEndTheString() {
        val inside = "[\"" + bs + "\"" + "[".repeat(10_000) + "\"]"
        OutsideJson.requireShallow(inside)
        assertEquals(1, OutsideJson.jsonArray(inside).length())
    }

    @Test fun anEscapedBackslashBeforeAQuoteDoesEndTheString() {
        // The string holds one backslash, so the quote after it ends the string.
        val ended = "[\"" + bs + bs + "\","
        refused(ended + "[".repeat(limit) + "]".repeat(limit) + "]")
        OutsideJson.requireShallow(ended + "[".repeat(limit - 1) + "]".repeat(limit - 1) + "]")
    }

    @Test fun closingBracketsLowerTheDepth() {
        OutsideJson.requireShallow("[]".repeat(100_000))
        OutsideJson.requireShallow("[" + "[1],".repeat(100_000) + "2]")
        OutsideJson.requireShallow("]]]]" + arrays(limit))
    }

    @Test fun aTextCannotHideBracketsFromTheCheck() {
        val deep = "[".repeat(limit + 1)
        // The parser of Android reads comments, single quotes, and words that hold a quote.
        val attempts = listOf(
            "/* \" */ $deep",
            "// \"\n$deep",
            "# \"\n$deep",
            "['\"',$deep",
            "[a\",$deep",
            "[true\",$deep",
            "{a=1;b=$deep",
            "{'a':'x'}",
            "[" + Char(0) + "]",
            "[1,2]" + Char(0x7F)
        )
        for (text in attempts) refused(text)
    }

    @Test fun onlyTheEscapesOfJsonPass() {
        val allowed = listOf("\"", bs, "/", "b", "f", "n", "r", "t", "u00e9", "uD83D")
        for (escape in allowed) OutsideJson.requireShallow("[\"a" + bs + escape + "b\"]")
        for (escape in listOf("x", "u12", "u12zz", "'", "u")) {
            refused("[\"a" + bs + escape + "b\"]")
        }
        refused("[\"a" + bs + "u12")
        // A backslash at the end belongs to a string that has no end, which the parser refuses.
        OutsideJson.requireShallow("[\"a" + bs)
        assertThrows(JSONException::class.java) { val _ = OutsideJson.jsonArray("[\"a" + bs) }
    }

    @Test fun aByteOrderMarkAndAnyWhitespaceOfJsonPass() {
        OutsideJson.requireShallow(Char(0xFEFF) + " \n\r\t[ 1 , {\"a\" : null } ] \n")
        OutsideJson.requireShallow("[true,false,null,-1.5e+3,0,\"x\"]")
    }

    @Test fun everyFixtureOfTheLiveAnswersPasses() {
        var deepest = 0
        File("src/test/resources/fixtures").walkTopDown().filter { it.extension == "json" }
            .forEach { file ->
                val text = file.readText()
                OutsideJson.requireShallow(text)
                deepest = maxOf(deepest, depth(Broken.tree(JSONObject(text))))
            }
        assertTrue("The fixtures nest $deepest levels", deepest in 5..12)
        assertTrue(
            "The limit $limit is less than five times the deepest fixture, $deepest",
            limit >= 5 * deepest
        )
    }

    private fun depth(tree: Any?): Int = when (tree) {
        is Map<*, *> -> 1 + (tree.values.maxOfOrNull(::depth) ?: 0)
        is List<*> -> 1 + (tree.maxOfOrNull(::depth) ?: 0)
        else -> 0
    }

    @Test fun aTextOfFiveMegabytesIsCheckedFast() {
        val entry = "{\"title\":\"A song [with] " + bs + "\"brackets" + bs + "\" {inside}\"," +
            "\"id\":12345,\"tags\":[\"a\",\"b\"]},"
        val text = "[" + entry.repeat(5_000_000 / entry.length) + "1]"
        assertTrue(text.length >= 4_900_000)
        // The fastest of several runs tells the time of the check. The others also hold what else
        // the machine did.
        fun fastest(work: () -> Unit) = (1..6).minOf {
            val before = System.nanoTime()
            work()
            (System.nanoTime() - before) / 1_000_000
        }
        val millis = fastest { OutsideJson.requireShallow(text) }
        assertTrue("One check of 5 MB took $millis ms", millis < 100)
        val open = "[".repeat(5_000_000)
        val refusal = fastest { refused(open) }
        assertTrue("A refusal took $refusal ms", refusal < 100)
    }
}
