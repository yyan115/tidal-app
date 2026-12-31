package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the copy on the phone holds and a list with a gap does not stays in its place. */
class KeptEntriesTest {
    private fun kept(answer: String, copy: String) =
        withKept(answer.toList(), copy.toList()) { it }.joinToString("")

    @Test fun whatIsMissingStaysBehindTheItemThatItFollowed() {
        assertEquals("abc", kept("ac", "abc"))
        assertEquals("abc", kept("bc", "abc"))
        assertEquals("abc", kept("ab", "abc"))
        assertEquals("abc", kept("", "abc"))
        assertEquals("abc", kept("abc", ""))
        assertEquals("xabcyz", kept("xayz", "abc"))
    }
}
