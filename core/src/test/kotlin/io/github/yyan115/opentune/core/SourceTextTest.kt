package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceTextTest {
    @Test fun twoLayoutsOfTheSameCodeGiveTheSameText() {
        val broken = "call(\n    first,\n    second,\n)"
        assertEquals(SourceText.squeeze("call(first, second)"), SourceText.squeeze(broken))
        assertTrue(SourceText.holds(broken, "call(first, second)"))
        assertFalse(SourceText.holds(broken, "call(second, first)"))
    }

    @Test fun commentsAreRemovedAndStringsAreKept() {
        val text =
            "val a = 1 // note\nval url = \"https://example.org\" /* more\n" +
                "lines */ val b = '/'\n"
        val code = SourceText.code(text)
        assertFalse(code.contains("note"))
        assertFalse(code.contains("more"))
        assertTrue(code.contains("https://example.org"))
        assertTrue(code.contains("'/'"))
        assertEquals(text.count { it == '\n' }, code.count { it == '\n' })
    }

    @Test fun aCallIsFoundWithAllItsLines() {
        val code =
            "fun f() {\n    Row(\n        a = \"(\",\n        b = g(1)\n    ) { inner() }\n" +
                "    other()\n}"
        val calls = SourceText.find(code, "Row")
        assertEquals(1, calls.size)
        assertEquals(2, calls.single().line)
        assertTrue(calls.single().squeezed.endsWith("b=g(1))"))
        assertTrue(
            SourceText.find(code, "Row", withBlock = true).single().squeezed.endsWith("{inner()}")
        )
        assertTrue(SourceText.find(code, "ow").isEmpty())
    }
}
