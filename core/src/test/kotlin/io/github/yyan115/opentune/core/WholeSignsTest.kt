package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class WholeSignsTest {
    private val emoji = String(Character.toChars(0x1F600))
    private val high = emoji.first()
    private val low = emoji.last()

    @Test fun aTextOfPlainSignsIsCutLikeTake() {
        val text = "Walk of life"
        for (count in 0..text.length + 2) {
            assertEquals("first $count", text.take(count), text.takeWholeSigns(count))
            assertEquals("last $count", text.takeLast(count), text.takeLastWholeSigns(count))
        }
    }

    @Test fun aTextThatFitsIsGivenBack() {
        val text = "a" + emoji
        assertSame(text, text.takeWholeSigns(text.length))
        assertSame(text, text.takeWholeSigns(text.length + 10))
        assertSame(text, text.takeLastWholeSigns(text.length))
        assertSame(text, text.takeLastWholeSigns(Int.MAX_VALUE))
    }

    @Test fun aCutBeforeASignKeepsTheWholeSign() {
        // The sign is at the chars 2 and 3 of "ab" + emoji + "cd".
        val text = "ab" + emoji + "cd"
        assertEquals("ab", text.takeWholeSigns(2))
        assertEquals("ab" + emoji, text.takeWholeSigns(4))
        assertEquals("ab" + emoji + "c", text.takeWholeSigns(5))
    }

    @Test fun aCutInsideASignEndsBeforeIt() {
        val text = "ab" + emoji + "cd"
        assertEquals("ab", text.takeWholeSigns(3))
        assertEquals("", emoji.takeWholeSigns(1))
        assertEquals("", emoji.takeWholeSigns(0))
        assertEquals(emoji, (emoji + emoji).takeWholeSigns(3))
    }

    @Test fun aCutInsideASignAtTheEndStartsAfterIt() {
        val text = "ab" + emoji + "cd"
        assertEquals("cd", text.takeLastWholeSigns(3))
        assertEquals(emoji + "cd", text.takeLastWholeSigns(4))
        assertEquals("d", text.takeLastWholeSigns(1))
        assertEquals("", emoji.takeLastWholeSigns(1))
        assertEquals(emoji, (emoji + emoji).takeLastWholeSigns(3))
    }

    @Test fun halvesThatAreNoPairAreCutLikeTake() {
        // A lone half is no sign that can be kept whole, so it counts as one char.
        assertEquals("a" + high, ("a" + high + "b").takeWholeSigns(2))
        assertEquals("a" + low, ("a" + low + "b").takeWholeSigns(2))
        assertEquals(low + "b", ("a" + low + "b").takeLastWholeSigns(2))
        assertEquals("b", ("a" + high + "b").takeLastWholeSigns(1))
        assertEquals("" + high + high, ("" + high + high + high).takeWholeSigns(2))
    }

    @Test fun aCutNeverEndsInHalfASign() {
        val text = "x" + emoji + "yy" + emoji + emoji + "z"
        for (count in 0..text.length) {
            val first = text.takeWholeSigns(count)
            val last = text.takeLastWholeSigns(count)
            assertEquals("first $count", first, first.wellFormed())
            assertEquals("last $count", last, last.wellFormed())
            // At most one char is dropped, for a pair.
            if (first.length !in count - 1..count) fail("first $count has ${first.length} chars")
            if (last.length !in count - 1..count) fail("last $count has ${last.length} chars")
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun aNegativeCountIsRefused() {
        val _ = "text".takeWholeSigns(-1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aNegativeCountFromTheEndIsRefused() {
        val _ = "text".takeLastWholeSigns(-1)
    }
}
