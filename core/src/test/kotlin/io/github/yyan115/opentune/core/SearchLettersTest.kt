package io.github.yyan115.opentune.core

import java.text.Normalizer
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** A name is worked out sign by sign, with the answer that the name as a whole would have. */
class SearchLettersTest {
    private fun differing(names: Sequence<String>) =
        names.filter { plainLetters(it) != plainTogether(it) }.take(5).toList()

    @Test fun everySignBetweenLettersIsAnsweredAsInTheWhole() {
        val signs = (0..Char.MAX_VALUE.code).asSequence().map(Int::toChar)
        assertEquals(emptyList<String>(), differing(signs.map { "e" + it + " o" + it + it }))
    }

    @Test fun mixedNamesAreAnsweredAsInTheWhole() {
        // Accented letters, letters with a sign of their own, marks, Korean parts and syllables,
        // kana with and without its mark and signs that Unicode replaces by others.
        val signs = "aeoAE éøßœİйёάがア가 " + listOf(
            0x0301, 0x0308, 0x3099, 0x0654, 0x09BE, 0x1100, 0x1161, 0x11A8, 0x212B, 0x2126,
            0xF900, 0x2019, 0xFB01, 0xD83D, 0xDC69
        ).map(Int::toChar).joinToString("")
        val random = Random(1)
        val names = generateSequence {
            String(CharArray(1 + random.nextInt(8)) { signs[random.nextInt(signs.length)] })
        }.take(20_000)
        assertEquals(emptyList<String>(), differing(names))
    }

    private fun apart(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)

    @Test fun aNameStoredWithItsSignsApartIsFoundByAPartOfIt() {
        // Each name with a part that a search finds in it, as it is typed.
        val parts = mapOf(
            "がんばれ" to "か",
            "Ещё раз" to "Еще",
            "한글" to Char(0x1112).toString(),
            "أحمد" to Char(0x0627).toString(),
            "Déjà" to "deja"
        )
        val lost = parts.filterNot { (name, part) ->
            SearchWords(part).matches(searchText(apart(name)))
        }.keys
        assertEquals(emptySet<String>(), lost)
        // The signs of a part can be apart as well, as in a name that is copied from a file.
        val start = apart("がんば").dropLast(1)
        assertEquals(true, SearchWords(start).matches(searchText(apart("がんばれ"))))
    }

    @Test fun theCapitalSharpSIsFoundAsTheSmallOne() {
        listOf("strasse", "straße", "STRAẞE").forEach {
            assertEquals(it, true, SearchWords(it).matches(searchText("STRAẞE")))
        }
    }

    @Test fun aNameThatStaysIsNotCopied() {
        listOf("Night walk", "夜の散歩", "Москва").forEach { assert(plainLetters(it) === it) }
    }
}
